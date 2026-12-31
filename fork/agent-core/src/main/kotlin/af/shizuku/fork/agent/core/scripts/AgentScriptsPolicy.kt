package af.shizuku.fork.agent.core.scripts

import af.shizuku.fork.agent.core.settings.AgentSettingsProtocol
import af.shizuku.fork.agent.core.settings.ProtocolReply
import af.shizuku.fork.agent.core.tokens.AgentTokenRecord
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

sealed class SaveScriptPlan {
    data class Invalid(
        val reply: ProtocolReply,
    ) : SaveScriptPlan()

    data class Ready(
        val existingId: Long?,
        val title: String,
        val script: String,
        val autoRun: Boolean,
        val backupEntry: ScriptBackupEntry?,
        val isUpdate: Boolean,
    ) : SaveScriptPlan()
}

sealed class DisableScriptPlan {
    data class Invalid(
        val reply: ProtocolReply,
    ) : DisableScriptPlan()

    data class Ready(
        val target: ScriptRecord,
        val changed: Boolean,
        val backupEntry: ScriptBackupEntry?,
    ) : DisableScriptPlan()
}

sealed class DeleteScriptPlan {
    data class Invalid(
        val reply: ProtocolReply,
    ) : DeleteScriptPlan()

    data class Ready(
        val target: ScriptRecord,
        val backupEntry: ScriptBackupEntry,
    ) : DeleteScriptPlan()
}

object AgentScriptsPolicy {
    const val ACTION_LIST = "af.shizuku.manager.action.scripts.LIST"
    const val ACTION_GET = "af.shizuku.manager.action.scripts.GET"
    const val ACTION_SAVE = "af.shizuku.manager.action.scripts.SAVE"
    const val ACTION_DISABLE = "af.shizuku.manager.action.scripts.DISABLE"
    const val ACTION_DELETE = "af.shizuku.manager.action.scripts.DELETE"

    const val EXTRA_ID = "id"
    const val EXTRA_TITLE = "title"
    const val EXTRA_SCRIPT_BASE64 = "script_base64"
    const val EXTRA_AUTO_RUN = "auto_run"

    const val MAX_TITLE_LENGTH = 120
    const val MAX_SCRIPT_BYTES = 65_536
    const val MAX_BACKUPS = 50
    const val AUTO_RUN_TIMEOUT_MS = 60_000L

    private val json = Json

    private val BASE64_DECODE_TABLE =
        IntArray(128) { -1 }.apply {
            for (c in 'A'..'Z') this[c.code] = c - 'A'
            for (c in 'a'..'z') this[c.code] = c - 'a' + 26
            for (c in '0'..'9') this[c.code] = c - '0' + 52
            this['+'.code] = 62
            this['-'.code] = 62
            this['/'.code] = 63
            this['_'.code] = 63
        }

    fun decodeBase64Utf8(encoded: String): String {
        val clean = encoded.filterNot { it.isWhitespace() }
        if (clean.isEmpty()) return ""
        val rem = clean.length % 4
        require(rem != 1) { "Invalid base64 length" }
        val padded =
            when (rem) {
                2 -> "$clean=="
                3 -> "$clean="
                else -> clean
            }
        val out = ByteArray((padded.length / 4) * 3)
        var outIdx = 0
        var i = 0
        while (i < padded.length) {
            val c0 = padded[i]
            val c1 = padded[i + 1]
            val c2 = padded[i + 2]
            val c3 = padded[i + 3]
            val v0 = decodeChar(c0)
            val v1 = decodeChar(c1)
            require(v0 >= 0 && v1 >= 0) { "Invalid base64 character" }
            val pad2 = c2 == '='
            val pad3 = c3 == '='
            if (pad2) {
                require(pad3 && i + 4 == padded.length) { "Invalid base64 padding" }
                out[outIdx++] = ((v0 shl 2) or (v1 shr 4)).toByte()
            } else if (pad3) {
                require(i + 4 == padded.length) { "Invalid base64 padding" }
                val v2 = decodeChar(c2)
                require(v2 >= 0) { "Invalid base64 character" }
                out[outIdx++] = ((v0 shl 2) or (v1 shr 4)).toByte()
                out[outIdx++] = (((v1 and 0x0F) shl 4) or (v2 shr 2)).toByte()
            } else {
                val v2 = decodeChar(c2)
                val v3 = decodeChar(c3)
                require(v2 >= 0 && v3 >= 0) { "Invalid base64 character" }
                out[outIdx++] = ((v0 shl 2) or (v1 shr 4)).toByte()
                out[outIdx++] = (((v1 and 0x0F) shl 4) or (v2 shr 2)).toByte()
                out[outIdx++] = (((v2 and 0x03) shl 6) or v3).toByte()
            }
            i += 4
        }
        require(outIdx <= MAX_SCRIPT_BYTES) { "Script exceeds maximum size of $MAX_SCRIPT_BYTES bytes" }
        return out.copyOf(outIdx).toString(Charsets.UTF_8)
    }

    private fun decodeChar(c: Char): Int = if (c.code < 128) BASE64_DECODE_TABLE[c.code] else -1

    fun parseOptionalId(rawId: String?): Long? {
        val trimmed = rawId?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        return trimmed.toLongOrNull() ?: throw IllegalArgumentException("Invalid script id '$rawId'")
    }

    fun parseAutoRun(
        raw: String?,
        defaultValue: Boolean,
    ): Boolean {
        val trimmed = raw?.trim()?.lowercase().orEmpty()
        if (trimmed.isEmpty()) return defaultValue
        return when (trimmed) {
            "true", "1" -> true
            "false", "0" -> false
            else -> throw IllegalArgumentException("Invalid auto_run '$raw'")
        }
    }

    fun findTarget(
        id: Long?,
        title: String?,
        scripts: List<ScriptRecord>,
    ): ScriptRecord? =
        when {
            id != null -> scripts.firstOrNull { it.id == id }
            !title.isNullOrBlank() -> scripts.firstOrNull { it.title == title.trim() }
            else -> null
        }

    fun attributionFor(
        scriptId: Long,
        meta: ScriptMetaState,
    ): ScriptAttribution? = meta.attributions.firstOrNull { it.scriptId == scriptId }

    fun scriptsAssociatedWithToken(
        tokenId: String,
        scripts: List<ScriptRecord>,
        meta: ScriptMetaState,
    ): List<ScriptRecord> {
        val matchingIds =
            meta.attributions
                .filter { it.createdByTokenId == tokenId || it.lastEditedByTokenId == tokenId }
                .map { it.scriptId }
                .toSet()
        return scripts.filter { it.id in matchingIds }
    }

    fun recordSaveMeta(
        meta: ScriptMetaState,
        scriptId: Long,
        isUpdate: Boolean,
        backupEntry: ScriptBackupEntry?,
        token: AgentTokenRecord,
        nowMs: Long,
    ): ScriptMetaState {
        val existingAttr = meta.attributions.firstOrNull { it.scriptId == scriptId }
        val updatedAttr =
            ScriptAttribution(
                scriptId = scriptId,
                createdByTokenId = if (isUpdate) existingAttr?.createdByTokenId else token.id,
                createdByTokenName = if (isUpdate) existingAttr?.createdByTokenName else token.name,
                lastEditedByTokenId = token.id,
                lastEditedByTokenName = token.name,
                lastEditedAtMs = nowMs,
            )
        val nextAttrs = meta.attributions.filterNot { it.scriptId == scriptId } + updatedAttr
        val nextBackups = appendBackup(meta.backups, backupEntry)
        return ScriptMetaState(attributions = nextAttrs, backups = nextBackups)
    }

    fun recordDeleteMeta(
        meta: ScriptMetaState,
        scriptId: Long,
        backupEntry: ScriptBackupEntry,
    ): ScriptMetaState =
        ScriptMetaState(
            attributions = meta.attributions.filterNot { it.scriptId == scriptId },
            backups = appendBackup(meta.backups, backupEntry),
        )

    private fun appendBackup(
        existing: List<ScriptBackupEntry>,
        entry: ScriptBackupEntry?,
    ): List<ScriptBackupEntry> {
        if (entry == null) return existing
        val combined = existing + entry
        return if (combined.size > MAX_BACKUPS) combined.takeLast(MAX_BACKUPS) else combined
    }

    fun buildListReply(
        scripts: List<ScriptRecord>,
        meta: ScriptMetaState,
    ): ProtocolReply {
        val arr =
            buildJsonArray {
                for (s in scripts) {
                    val attr = attributionFor(s.id, meta)
                    add(
                        buildJsonObject {
                            put("id", s.id)
                            put("title", s.title)
                            put("autoRun", s.autoRun)
                            put("createdAt", s.createdAtMs)
                            put("updatedAt", s.updatedAtMs)
                            put("managedByAgent", attr != null)
                            if (attr != null) put("managedByTokenName", attr.lastEditedByTokenName)
                        },
                    )
                }
            }
        val obj =
            buildJsonObject {
                put("ok", true)
                put("scripts", arr)
            }
        return ProtocolReply(AgentSettingsProtocol.RESULT_OK, json.encodeToString(JsonObject.serializer(), obj))
    }

    fun buildGetReply(
        rawId: String?,
        rawTitle: String?,
        scripts: List<ScriptRecord>,
        meta: ScriptMetaState,
    ): ProtocolReply {
        val id =
            try {
                parseOptionalId(rawId)
            } catch (e: IllegalArgumentException) {
                return AgentSettingsProtocol.errorReply(
                    AgentSettingsProtocol.RESULT_BAD_REQUEST,
                    "bad_value",
                    detail = e.message ?: "",
                )
            }
        val title = rawTitle?.trim()?.takeIf { it.isNotEmpty() }
        if (id == null && title == null) {
            return AgentSettingsProtocol.errorReply(AgentSettingsProtocol.RESULT_BAD_REQUEST, "missing_id_or_title")
        }
        val found =
            findTarget(id, title, scripts)
                ?: return AgentSettingsProtocol.errorReply(AgentSettingsProtocol.RESULT_BAD_REQUEST, "not_found")
        val attr = attributionFor(found.id, meta)
        val obj =
            buildJsonObject {
                put("ok", true)
                put(
                    "script",
                    buildJsonObject {
                        put("id", found.id)
                        put("title", found.title)
                        put("script", found.script)
                        put("autoRun", found.autoRun)
                        put("createdAt", found.createdAtMs)
                        put("updatedAt", found.updatedAtMs)
                        put("managedByAgent", attr != null)
                        if (attr != null) put("managedByTokenName", attr.lastEditedByTokenName)
                    },
                )
            }
        return ProtocolReply(AgentSettingsProtocol.RESULT_OK, json.encodeToString(JsonObject.serializer(), obj))
    }

    fun planSave(
        rawId: String?,
        rawTitle: String?,
        rawScriptBase64: String?,
        rawAutoRun: String?,
        existing: List<ScriptRecord>,
        token: AgentTokenRecord,
        nowMs: Long,
    ): SaveScriptPlan {
        val id =
            try {
                parseOptionalId(rawId)
            } catch (e: IllegalArgumentException) {
                return SaveScriptPlan.Invalid(
                    AgentSettingsProtocol.errorReply(
                        AgentSettingsProtocol.RESULT_BAD_REQUEST,
                        "bad_value",
                        detail = e.message ?: "",
                    ),
                )
            }

        val current =
            if (id != null) {
                existing.firstOrNull { it.id == id }
                    ?: return SaveScriptPlan.Invalid(
                        AgentSettingsProtocol.errorReply(AgentSettingsProtocol.RESULT_BAD_REQUEST, "not_found"),
                    )
            } else {
                null
            }

        val title = (rawTitle?.trim()?.takeIf { it.isNotEmpty() } ?: current?.title).orEmpty()
        if (title.isEmpty()) {
            return SaveScriptPlan.Invalid(
                AgentSettingsProtocol.errorReply(AgentSettingsProtocol.RESULT_BAD_REQUEST, "missing_title"),
            )
        }
        if (title.length > MAX_TITLE_LENGTH) {
            return SaveScriptPlan.Invalid(
                AgentSettingsProtocol.errorReply(
                    AgentSettingsProtocol.RESULT_BAD_REQUEST,
                    "bad_value",
                    detail = "Title exceeds $MAX_TITLE_LENGTH characters",
                ),
            )
        }

        if (rawScriptBase64.isNullOrBlank()) {
            return SaveScriptPlan.Invalid(
                AgentSettingsProtocol.errorReply(AgentSettingsProtocol.RESULT_BAD_REQUEST, "missing_script"),
            )
        }
        val decodedScript =
            try {
                decodeBase64Utf8(rawScriptBase64)
            } catch (e: IllegalArgumentException) {
                return SaveScriptPlan.Invalid(
                    AgentSettingsProtocol.errorReply(
                        AgentSettingsProtocol.RESULT_BAD_REQUEST,
                        "bad_base64",
                        detail = e.message ?: "",
                    ),
                )
            }
        if (decodedScript.isBlank()) {
            return SaveScriptPlan.Invalid(
                AgentSettingsProtocol.errorReply(AgentSettingsProtocol.RESULT_BAD_REQUEST, "missing_script"),
            )
        }

        val autoRun =
            try {
                parseAutoRun(rawAutoRun, defaultValue = current?.autoRun ?: false)
            } catch (e: IllegalArgumentException) {
                return SaveScriptPlan.Invalid(
                    AgentSettingsProtocol.errorReply(
                        AgentSettingsProtocol.RESULT_BAD_REQUEST,
                        "bad_value",
                        detail = e.message ?: "",
                    ),
                )
            }

        val backup =
            current?.let {
                ScriptBackupEntry(
                    scriptId = it.id,
                    title = it.title,
                    script = it.script,
                    autoRun = it.autoRun,
                    backedUpAtMs = nowMs,
                    reason = "update",
                    tokenId = token.id,
                    tokenName = token.name,
                )
            }

        return SaveScriptPlan.Ready(
            existingId = current?.id,
            title = title,
            script = decodedScript,
            autoRun = autoRun,
            backupEntry = backup,
            isUpdate = current != null,
        )
    }

    fun planDisable(
        rawId: String?,
        rawTitle: String?,
        existing: List<ScriptRecord>,
        token: AgentTokenRecord,
        nowMs: Long,
    ): DisableScriptPlan {
        val id =
            try {
                parseOptionalId(rawId)
            } catch (e: IllegalArgumentException) {
                return DisableScriptPlan.Invalid(
                    AgentSettingsProtocol.errorReply(
                        AgentSettingsProtocol.RESULT_BAD_REQUEST,
                        "bad_value",
                        detail = e.message ?: "",
                    ),
                )
            }
        val title = rawTitle?.trim()?.takeIf { it.isNotEmpty() }
        if (id == null && title == null) {
            return DisableScriptPlan.Invalid(
                AgentSettingsProtocol.errorReply(AgentSettingsProtocol.RESULT_BAD_REQUEST, "missing_id_or_title"),
            )
        }
        val target =
            findTarget(id, title, existing)
                ?: return DisableScriptPlan.Invalid(
                    AgentSettingsProtocol.errorReply(AgentSettingsProtocol.RESULT_BAD_REQUEST, "not_found"),
                )
        val backup =
            if (target.autoRun) {
                ScriptBackupEntry(
                    scriptId = target.id,
                    title = target.title,
                    script = target.script,
                    autoRun = true,
                    backedUpAtMs = nowMs,
                    reason = "disable",
                    tokenId = token.id,
                    tokenName = token.name,
                )
            } else {
                null
            }
        return DisableScriptPlan.Ready(target = target, changed = target.autoRun, backupEntry = backup)
    }

    fun planDelete(
        rawId: String?,
        rawTitle: String?,
        existing: List<ScriptRecord>,
        token: AgentTokenRecord,
        nowMs: Long,
    ): DeleteScriptPlan {
        val id =
            try {
                parseOptionalId(rawId)
            } catch (e: IllegalArgumentException) {
                return DeleteScriptPlan.Invalid(
                    AgentSettingsProtocol.errorReply(
                        AgentSettingsProtocol.RESULT_BAD_REQUEST,
                        "bad_value",
                        detail = e.message ?: "",
                    ),
                )
            }
        val title = rawTitle?.trim()?.takeIf { it.isNotEmpty() }
        if (id == null && title == null) {
            return DeleteScriptPlan.Invalid(
                AgentSettingsProtocol.errorReply(AgentSettingsProtocol.RESULT_BAD_REQUEST, "missing_id_or_title"),
            )
        }
        val target =
            findTarget(id, title, existing)
                ?: return DeleteScriptPlan.Invalid(
                    AgentSettingsProtocol.errorReply(AgentSettingsProtocol.RESULT_BAD_REQUEST, "not_found"),
                )
        val backup =
            ScriptBackupEntry(
                scriptId = target.id,
                title = target.title,
                script = target.script,
                autoRun = target.autoRun,
                backedUpAtMs = nowMs,
                reason = "delete",
                tokenId = token.id,
                tokenName = token.name,
            )
        return DeleteScriptPlan.Ready(target = target, backupEntry = backup)
    }

    fun buildSaveReply(
        id: Long,
        title: String,
        autoRun: Boolean,
        created: Boolean,
        backedUpPrevious: Boolean,
    ): ProtocolReply {
        val obj =
            buildJsonObject {
                put("ok", true)
                put("id", id)
                put("title", title)
                put("autoRun", autoRun)
                put("created", created)
                put("backedUpPrevious", backedUpPrevious)
            }
        return ProtocolReply(AgentSettingsProtocol.RESULT_OK, json.encodeToString(JsonObject.serializer(), obj))
    }

    fun buildDisableReply(
        id: Long,
        title: String,
        changed: Boolean,
    ): ProtocolReply {
        val obj =
            buildJsonObject {
                put("ok", true)
                put("id", id)
                put("title", title)
                put("autoRun", false)
                put("changed", changed)
            }
        return ProtocolReply(AgentSettingsProtocol.RESULT_OK, json.encodeToString(JsonObject.serializer(), obj))
    }

    fun buildDeleteReply(
        id: Long,
        title: String,
    ): ProtocolReply {
        val obj =
            buildJsonObject {
                put("ok", true)
                put("id", id)
                put("title", title)
                put("deleted", true)
                put("backedUpPrevious", true)
            }
        return ProtocolReply(AgentSettingsProtocol.RESULT_OK, json.encodeToString(JsonObject.serializer(), obj))
    }
}
