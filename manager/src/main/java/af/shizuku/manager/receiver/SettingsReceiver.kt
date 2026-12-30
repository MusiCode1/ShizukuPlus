package af.shizuku.manager.receiver

import af.shizuku.manager.ShizukuSettings
import af.shizuku.manager.utils.SettingsBackupManager
import android.content.Context
import android.content.Intent
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.lang.reflect.Modifier

/**
 * Token-authenticated read/write of Shizuku+ settings for local automation and agents (`am broadcast`
 * from shell over ADB/SSH). Extends [AuthenticatedReceiver], so the existing `auth` token is checked
 * first; additionally gated by the local access level, which cannot be changed via
 * this receiver itself.
 */
class SettingsReceiver : AuthenticatedReceiver() {
    override fun onAuthenticated(
        context: Context,
        intent: Intent,
    ) {
        val access = AgentAccess.current()
        if (access == AgentAccess.SERVICE) {
            reply(RESULT_REFUSED, JSONObject().put("ok", false).put("error", "agent_settings_api_disabled"))
            return
        }
        if (intent.action == ACTION_SET && !access.canWrite) {
            reply(RESULT_REFUSED, JSONObject().put("ok", false).put("error", "read_only"))
            return
        }
        val prefs = ShizukuSettings.getPreferences()
        if (prefs == null) {
            reply(RESULT_ERROR, JSONObject().put("ok", false).put("error", "preferences_unavailable"))
            return
        }

        try {
            val (code, out) =
                when (intent.action) {
                    ACTION_GET -> handleGet(intent, prefs.all)
                    ACTION_SET -> handleSet(context, intent, prefs.all)
                    ACTION_LIST -> handleList(prefs.all, access)
                    else -> RESULT_BAD_REQUEST to JSONObject().put("ok", false).put("error", "unknown_action")
                }
            reply(code, out)
        } catch (e: IllegalArgumentException) {
            reply(
                RESULT_BAD_REQUEST,
                JSONObject().put("ok", false).put("error", "bad_value").put("detail", e.message ?: ""),
            )
        } catch (e: JSONException) {
            reply(
                RESULT_BAD_REQUEST,
                JSONObject().put("ok", false).put("error", "bad_json").put("detail", e.message ?: ""),
            )
        } catch (e: Exception) {
            reply(
                RESULT_ERROR,
                JSONObject().put("ok", false).put("error", "exception").put("detail", e.javaClass.simpleName),
            )
        }
    }

    private fun handleGet(
        intent: Intent,
        all: Map<String, *>,
    ): Pair<Int, JSONObject> {
        val key = intent.getStringExtra(EXTRA_KEY)?.trim().orEmpty()
        if (key.isEmpty()) {
            return RESULT_BAD_REQUEST to JSONObject().put("ok", false).put("error", "missing_key")
        }
        if (AgentSettingsPolicy.isSecretKey(key)) {
            return RESULT_BAD_REQUEST to JSONObject().put("ok", false).put("error", "secret_key").put("key", key)
        }
        return RESULT_OK to
            JSONObject()
                .put("ok", true)
                .put("key", key)
                .put("exists", all.containsKey(key))
                .put("value", if (all.containsKey(key)) JSONObject.wrap(all[key]) else JSONObject.NULL)
    }

    private fun handleSet(
        context: Context,
        intent: Intent,
        before: Map<String, *>,
    ): Pair<Int, JSONObject> {
        val trustPrivileged = ShizukuSettings.isAgentSettingsPrivilegedEnabled()
        val jsonExtra = intent.getStringExtra(EXTRA_JSON)?.trim().orEmpty()
        val targetKeys: List<String>
        val payload: JSONObject

        if (jsonExtra.isNotEmpty()) {
            val raw = JSONObject(jsonExtra)
            val keys = raw.keys().asSequence().filter { it != "_version" }.toList()
            val forbidden = keys.firstOrNull { AgentSettingsPolicy.isForbiddenSetKey(it) }
            if (forbidden != null) {
                return RESULT_BAD_REQUEST to
                    JSONObject().put("ok", false).put("error", "forbidden_key").put("key", forbidden)
            }
            targetKeys = keys
            payload = raw.put("_version", 1)
        } else {
            val key = intent.getStringExtra(EXTRA_KEY)?.trim().orEmpty()
            val value = intent.getStringExtra(EXTRA_VALUE)
            if (key.isEmpty() || value == null) {
                return RESULT_BAD_REQUEST to
                    JSONObject().put("ok", false).put("error", "missing_key_or_value")
            }
            if (AgentSettingsPolicy.isForbiddenSetKey(key)) {
                return RESULT_BAD_REQUEST to
                    JSONObject().put("ok", false).put("error", "forbidden_key").put("key", key)
            }
            val typed = AgentSettingsPolicy.parseSingleValue(key, value, intent.getStringExtra(EXTRA_TYPE), before[key])
            targetKeys = listOf(key)
            payload = JSONObject().put(key, AgentSettingsPolicy.toJsonValue(typed)).put("_version", 1)
        }

        val ok =
            SettingsBackupManager.importAndCommit(
                context,
                payload.toString(),
                trustPrivileged = trustPrivileged,
            )
        val heldKeys = SettingsBackupManager.heldBack.keys.toList()
        if (heldKeys.isNotEmpty()) SettingsBackupManager.discardHeldBack()

        if (ok) {
            SettingsBackupManager.applyRestoredLive(context)
            SettingsBackupManager.requestAutoBackup(context)
        }

        val after = ShizukuSettings.getPreferences()?.all.orEmpty()
        val result =
            JSONObject()
                .put("ok", ok)
                .put("appliedLive", ok)
                .put("privilegedWritesAllowed", trustPrivileged)
                .put("heldBackKeys", JSONArray(heldKeys))
                .put(
                    "values",
                    JSONObject().apply {
                        targetKeys.filter { !AgentSettingsPolicy.isSecretKey(it) }.forEach { k ->
                            put(k, if (after.containsKey(k)) JSONObject.wrap(after[k]) else JSONObject.NULL)
                        }
                    },
                ).put("changedKeys", JSONArray(targetKeys.filter { after[it] != before[it] }))
        return (if (ok) RESULT_OK else RESULT_ERROR) to result
    }

    private fun handleList(all: Map<String, *>, access: AgentAccess): Pair<Int, JSONObject> {
        val entries = JSONArray()
        for (k in AgentSettingsPolicy.listableKeys()) {
            entries.put(
                JSONObject()
                    .put("key", k)
                    .put("privileged", SettingsBackupManager.PRIVILEGED_KEYS.containsKey(k))
                    .put("writable", access.canWrite && !AgentSettingsPolicy.isForbiddenSetKey(k))
                    .put("value", if (all.containsKey(k)) JSONObject.wrap(all[k]) else JSONObject.NULL),
            )
        }
        return RESULT_OK to
            JSONObject()
                .put("ok", true)
                .put("privilegedWritesAllowed", access == AgentAccess.EXTENDED)
                .put("settings", entries)
    }

    private fun reply(
        code: Int,
        payload: JSONObject,
    ) {
        setResult(code, payload.toString(), null)
    }

    companion object {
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
    }
}

internal object AgentSettingsPolicy {
    private val NEVER_SETTABLE =
        setOf(
            ShizukuSettings.Keys.KEY_AGENT_SETTINGS_READ_ONLY,
            ShizukuSettings.Keys.KEY_AGENT_SETTINGS_API_ENABLED,
            ShizukuSettings.Keys.KEY_AGENT_SETTINGS_PRIVILEGED_ENABLED,
        )

    private val PRIVATE_KEYS =
        setOf(
            "auth_token",
            "adbkey",
            ShizukuSettings.Keys.KEY_SHADOW_BINDER_HIDDEN_PACKAGES,
            ShizukuSettings.Keys.KEY_AUTOMATION_TRUSTED_NETWORKS,
            ShizukuSettings.Keys.KEY_AUTOMATION_AUTO_HIDE_PACKAGES,
            ShizukuSettings.Keys.KEY_AUTOMATION_APP_PROFILES_JSON,
            ShizukuSettings.Keys.KEY_PER_APP_DISABLED_SCOPES,
            ShizukuSettings.Keys.KEY_SHELL_ALLOWED_PACKAGES,
            ShizukuSettings.Keys.KEY_EXPORT_DIR_URI,
            ShizukuSettings.Keys.KEY_SENTRY_CUSTOM_DSN,
        )

    fun isForbiddenSetKey(key: String): Boolean = key in NEVER_SETTABLE || isSecretKey(key)

    fun isSecretKey(key: String): Boolean {
        val lower = key.lowercase()
        return lower in PRIVATE_KEYS ||
            "api_key" in lower ||
            "password" in lower ||
            "secret" in lower
    }

    fun listableKeys(): List<String> =
        ShizukuSettings.Keys::class.java.fields
            .filter { Modifier.isStatic(it.modifiers) && it.type == String::class.java }
            .map { it.get(null) as String }
            // The database cache can exceed the broadcast size limit.
            .filterNot { isSecretKey(it) || it == ShizukuSettings.Keys.KEY_REMOTE_DB_JSON }
            .distinct()
            .sorted()

    fun parseSingleValue(
        key: String,
        value: String,
        type: String?,
        existing: Any?,
    ): Any {
        val resolved =
            type?.trim()?.lowercase()
                ?: when (existing) {
                    is Boolean -> "boolean"
                    is Int -> "int"
                    is Long -> "long"
                    is Float -> "float"
                    is String -> "string"
                    is Set<*> -> "strings"
                    else -> if (value == "true" || value == "false") "boolean" else "string"
                }
        return when (resolved) {
            "boolean", "bool" ->
                when (value.lowercase()) {
                    "true", "1" -> true
                    "false", "0" -> false
                    else -> throw IllegalArgumentException("key=$key expected boolean, got '$value'")
                }

            "int", "integer" ->
                value.trim().toIntOrNull()
                    ?: throw IllegalArgumentException("key=$key expected int, got '$value'")

            "long" ->
                value.trim().toLongOrNull()
                    ?: throw IllegalArgumentException("key=$key expected long, got '$value'")

            "float", "double" ->
                value.trim().toFloatOrNull()
                    ?: throw IllegalArgumentException("key=$key expected float, got '$value'")

            "string", "str" -> value

            "strings", "string_set", "set" ->
                if (value.trim().startsWith("[")) {
                    val arr = JSONArray(value.trim())
                    (0 until arr.length()).map { arr.getString(it) }
                } else {
                    if (value.isEmpty()) emptyList() else value.split(",")
                }

            else -> throw IllegalArgumentException("key=$key unsupported type '$type'")
        }
    }

    fun toJsonValue(v: Any?): Any =
        when (v) {
            is List<*> -> JSONArray(v)
            is Set<*> -> JSONArray(v.toList())
            else -> v ?: JSONObject.NULL
        }
}
