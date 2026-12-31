package af.shizuku.fork.agent.core.settings

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive

object AgentSettingsPolicy {
    const val KEY_REMOTE_DB_JSON = "remote_db_json"

    private val NEVER_SETTABLE =
        setOf(
            "agent_settings_read_only",
            "agent_settings_api_enabled",
            "agent_settings_privileged_enabled",
        )

    private val PRIVATE_KEYS =
        setOf(
            "auth_token",
            "adbkey",
            "shadow_binder_hidden_packages",
            "automation_trusted_networks",
            "automation_auto_hide_packages",
            "automation_app_profiles_json",
            "per_app_disabled_scopes",
            "shell_allowed_packages",
            "export_dir_uri",
            "sentry_custom_dsn",
        )

    fun isForbiddenSetKey(key: String): Boolean = key in NEVER_SETTABLE || isSecretKey(key)

    fun isSecretKey(key: String): Boolean {
        val lower = key.lowercase()
        return lower in PRIVATE_KEYS ||
            "api_key" in lower ||
            "password" in lower ||
            "secret" in lower
    }

    fun filterListableKeys(declaredKeys: Collection<String>): List<String> =
        declaredKeys
            .filterNot { isSecretKey(it) || it == KEY_REMOTE_DB_JSON }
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

            "strings", "string_set", "set" -> {
                val trimmed = value.trim()
                if (trimmed.startsWith("[")) {
                    val element =
                        try {
                            Json.parseToJsonElement(trimmed)
                        } catch (e: Exception) {
                            throw IllegalArgumentException("key=$key invalid JSON array: ${e.message}")
                        }
                    element.jsonArray.map { item ->
                        val prim = item.jsonPrimitive
                        prim.content
                    }
                } else {
                    if (value.isEmpty()) emptyList() else value.split(",")
                }
            }

            else -> throw IllegalArgumentException("key=$key unsupported type '$type'")
        }
    }

    fun toJsonElement(v: Any?): JsonElement =
        when (v) {
            null -> JsonNull
            is JsonElement -> v
            is Boolean -> JsonPrimitive(v)
            is Number -> JsonPrimitive(v)
            is String -> JsonPrimitive(v)
            is List<*> -> JsonArray(v.map { toJsonElement(it) })
            is Set<*> -> JsonArray(v.map { toJsonElement(it) })
            else -> JsonPrimitive(v.toString())
        }
}
