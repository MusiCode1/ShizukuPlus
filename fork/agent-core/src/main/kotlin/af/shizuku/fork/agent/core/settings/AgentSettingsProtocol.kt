package af.shizuku.fork.agent.core.settings

import af.shizuku.fork.agent.core.tokens.AuthDenialReason
import af.shizuku.fork.agent.core.tokens.SettingsLevel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

data class ProtocolReply(
    val resultCode: Int,
    val jsonBody: String,
)

sealed class SetPlan {
    data class Invalid(
        val reply: ProtocolReply,
    ) : SetPlan()

    data class Ready(
        val targetKeys: List<String>,
        val importPayloadJson: String,
        val trustPrivileged: Boolean,
    ) : SetPlan()
}

object AgentSettingsProtocol {
    const val ACTION_GET = "af.shizuku.manager.action.settings.GET"
    const val ACTION_SET = "af.shizuku.manager.action.settings.SET"
    const val ACTION_LIST = "af.shizuku.manager.action.settings.LIST"

    const val EXTRA_KEY = "key"
    const val EXTRA_VALUE = "value"
    const val EXTRA_TYPE = "type"
    const val EXTRA_JSON = "json"

    const val RESULT_OK = 0
    const val RESULT_BAD_REQUEST = 1
    const val RESULT_REFUSED = 2
    const val RESULT_ERROR = 3

    private val json = Json

    fun errorReply(
        code: Int,
        error: String,
        key: String? = null,
        detail: String? = null,
    ): ProtocolReply {
        val obj =
            buildJsonObject {
                put("ok", false)
                put("error", error)
                if (key != null) put("key", key)
                if (detail != null) put("detail", detail)
            }
        return ProtocolReply(code, json.encodeToString(JsonObject.serializer(), obj))
    }

    fun refusalForAuth(reason: AuthDenialReason): ProtocolReply? =
        when (reason) {
            AuthDenialReason.MISSING_TOKEN,
            AuthDenialReason.INVALID_TOKEN,
            AuthDenialReason.REVOKED_TOKEN,
            -> null

            AuthDenialReason.SETTINGS_DISABLED ->
                errorReply(RESULT_REFUSED, "agent_settings_api_disabled")

            AuthDenialReason.SETTINGS_READ_ONLY ->
                errorReply(RESULT_REFUSED, "read_only")

            AuthDenialReason.SCRIPTS_DISABLED ->
                errorReply(RESULT_REFUSED, "agent_scripts_disabled")
        }

    fun buildListReply(
        listableKeys: List<String>,
        privilegedKeys: Set<String>,
        currentValues: Map<String, Any?>,
        level: SettingsLevel,
    ): ProtocolReply {
        val entries =
            buildJsonArray {
                for (k in listableKeys) {
                    add(
                        buildJsonObject {
                            put("key", k)
                            put("privileged", k in privilegedKeys)
                            put("writable", level.canWrite && !AgentSettingsPolicy.isForbiddenSetKey(k))
                            put("value", if (currentValues.containsKey(k)) AgentSettingsPolicy.toJsonElement(currentValues[k]) else JsonNull)
                        },
                    )
                }
            }
        val obj =
            buildJsonObject {
                put("ok", true)
                put("privilegedWritesAllowed", level.canEnablePrivileged)
                put("settings", entries)
            }
        return ProtocolReply(RESULT_OK, json.encodeToString(JsonObject.serializer(), obj))
    }

    fun buildGetReply(
        rawKey: String?,
        currentValues: Map<String, Any?>,
    ): ProtocolReply {
        val key = rawKey?.trim().orEmpty()
        if (key.isEmpty()) {
            return errorReply(RESULT_BAD_REQUEST, "missing_key")
        }
        if (AgentSettingsPolicy.isSecretKey(key)) {
            return errorReply(RESULT_BAD_REQUEST, "secret_key", key = key)
        }
        val obj =
            buildJsonObject {
                put("ok", true)
                put("key", key)
                put("exists", currentValues.containsKey(key))
                put("value", if (currentValues.containsKey(key)) AgentSettingsPolicy.toJsonElement(currentValues[key]) else JsonNull)
            }
        return ProtocolReply(RESULT_OK, json.encodeToString(JsonObject.serializer(), obj))
    }

    fun planSet(
        rawKey: String?,
        rawValue: String?,
        rawType: String?,
        rawJsonExtra: String?,
        before: Map<String, Any?>,
        level: SettingsLevel,
    ): SetPlan {
        if (!level.canRead) {
            return SetPlan.Invalid(errorReply(RESULT_REFUSED, "agent_settings_api_disabled"))
        }
        if (!level.canWrite) {
            return SetPlan.Invalid(errorReply(RESULT_REFUSED, "read_only"))
        }

        val jsonExtra = rawJsonExtra?.trim().orEmpty()
        if (jsonExtra.isNotEmpty()) {
            val parsed =
                try {
                    json.parseToJsonElement(jsonExtra)
                } catch (e: Exception) {
                    return SetPlan.Invalid(errorReply(RESULT_BAD_REQUEST, "bad_json", detail = e.message ?: ""))
                }
            val rawObj =
                parsed as? JsonObject
                    ?: return SetPlan.Invalid(errorReply(RESULT_BAD_REQUEST, "bad_json", detail = "Expected JSON object"))
            val keys = rawObj.keys.filter { it != "_version" }
            val forbidden = keys.firstOrNull { AgentSettingsPolicy.isForbiddenSetKey(it) }
            if (forbidden != null) {
                return SetPlan.Invalid(errorReply(RESULT_BAD_REQUEST, "forbidden_key", key = forbidden))
            }
            val payload =
                buildJsonObject {
                    rawObj.forEach { (k, v) -> put(k, v) }
                    put("_version", 1)
                }
            return SetPlan.Ready(
                targetKeys = keys,
                importPayloadJson = json.encodeToString(JsonObject.serializer(), payload),
                trustPrivileged = level.canEnablePrivileged,
            )
        }

        val key = rawKey?.trim().orEmpty()
        if (key.isEmpty() || rawValue == null) {
            return SetPlan.Invalid(errorReply(RESULT_BAD_REQUEST, "missing_key_or_value"))
        }
        if (AgentSettingsPolicy.isForbiddenSetKey(key)) {
            return SetPlan.Invalid(errorReply(RESULT_BAD_REQUEST, "forbidden_key", key = key))
        }
        val typed =
            try {
                AgentSettingsPolicy.parseSingleValue(key, rawValue, rawType, before[key])
            } catch (e: IllegalArgumentException) {
                return SetPlan.Invalid(errorReply(RESULT_BAD_REQUEST, "bad_value", detail = e.message ?: ""))
            }
        val payload =
            buildJsonObject {
                put(key, AgentSettingsPolicy.toJsonElement(typed))
                put("_version", 1)
            }
        return SetPlan.Ready(
            targetKeys = listOf(key),
            importPayloadJson = json.encodeToString(JsonObject.serializer(), payload),
            trustPrivileged = level.canEnablePrivileged,
        )
    }

    fun buildSetReply(
        ok: Boolean,
        trustPrivileged: Boolean,
        targetKeys: List<String>,
        heldBackKeys: List<String>,
        before: Map<String, Any?>,
        after: Map<String, Any?>,
    ): ProtocolReply {
        val values =
            buildJsonObject {
                targetKeys.filterNot { AgentSettingsPolicy.isSecretKey(it) }.forEach { k ->
                    put(k, if (after.containsKey(k)) AgentSettingsPolicy.toJsonElement(after[k]) else JsonNull)
                }
            }
        val changed = targetKeys.filter { after[it] != before[it] }
        val result =
            buildJsonObject {
                put("ok", ok)
                put("appliedLive", ok)
                put("privilegedWritesAllowed", trustPrivileged)
                put("heldBackKeys", JsonArray(heldBackKeys.map { JsonPrimitive(it) }))
                put("values", values)
                put("changedKeys", JsonArray(changed.map { JsonPrimitive(it) }))
            }
        return ProtocolReply(if (ok) RESULT_OK else RESULT_ERROR, json.encodeToString(JsonObject.serializer(), result))
    }
}
