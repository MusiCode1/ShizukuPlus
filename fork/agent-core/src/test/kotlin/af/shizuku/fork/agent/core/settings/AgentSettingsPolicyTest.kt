package af.shizuku.fork.agent.core.settings

import af.shizuku.fork.agent.core.tokens.AuthDenialReason
import af.shizuku.fork.agent.core.tokens.SettingsLevel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AgentSettingsPolicyTest {
    @Test
    fun secretAndForbiddenKeyRulesMatchContract() {
        for (secret in listOf(
            "auth_token",
            "adbkey",
            "virustotal_api_key",
            "pithus_api_key",
            "sentry_custom_dsn",
            "automation_trusted_networks",
            "shadow_binder_hidden_packages",
            "automation_app_profiles_json",
            "my_password",
            "some_secret_flag",
        )) {
            assertTrue(AgentSettingsPolicy.isSecretKey(secret), "Expected secret: $secret")
            assertTrue(AgentSettingsPolicy.isForbiddenSetKey(secret), "Expected forbidden: $secret")
        }

        for (legacyControl in listOf(
            "agent_settings_api_enabled",
            "agent_settings_read_only",
            "agent_settings_privileged_enabled",
        )) {
            assertFalse(AgentSettingsPolicy.isSecretKey(legacyControl))
            assertTrue(AgentSettingsPolicy.isForbiddenSetKey(legacyControl))
        }

        assertFalse(AgentSettingsPolicy.isSecretKey("watchdog"))
        assertFalse(AgentSettingsPolicy.isForbiddenSetKey("tcp_mode"))
    }

    @Test
    fun filterListableKeysRemovesSecretsAndRemoteDbCache() {
        val keys =
            AgentSettingsPolicy.filterListableKeys(
                listOf("watchdog", "tcp_mode", "watchdog", "auth_token", "remote_db_json", "sentry_custom_dsn"),
            )
        assertEquals(listOf("tcp_mode", "watchdog"), keys)
    }

    @Test
    fun parseSingleValueHandlesAllTypesAndRejectsInvalidInputs() {
        assertEquals(true, AgentSettingsPolicy.parseSingleValue("k", "true", null, false))
        assertEquals(false, AgentSettingsPolicy.parseSingleValue("k", "0", "bool", null))
        assertEquals("true", AgentSettingsPolicy.parseSingleValue("k", "true", null, "old"))
        assertEquals(42, AgentSettingsPolicy.parseSingleValue("k", " 42 ", "int", null))
        assertEquals(7L, AgentSettingsPolicy.parseSingleValue("k", "7", null, 1L))
        assertEquals(1.5f, AgentSettingsPolicy.parseSingleValue("k", "1.5", null, 0.5f))
        assertEquals(listOf("a", "b"), AgentSettingsPolicy.parseSingleValue("k", """["a","b"]""", null, setOf("x")))
        assertEquals(listOf("one", "two"), AgentSettingsPolicy.parseSingleValue("k", "one,two", "strings", null))
        assertEquals(emptyList<String>(), AgentSettingsPolicy.parseSingleValue("k", "", "strings", null))

        assertThrows(IllegalArgumentException::class.java) {
            AgentSettingsPolicy.parseSingleValue("k", "yes", "boolean", null)
        }
        assertThrows(IllegalArgumentException::class.java) {
            AgentSettingsPolicy.parseSingleValue("k", "4.5", "int", null)
        }
        assertThrows(IllegalArgumentException::class.java) {
            AgentSettingsPolicy.parseSingleValue("k", "x", "unknown", null)
        }
    }

    @Test
    fun protocolBuildsExactListGetSetAndAuthRefusalReplies() {
        assertNull(AgentSettingsProtocol.refusalForAuth(AuthDenialReason.MISSING_TOKEN))
        assertNull(AgentSettingsProtocol.refusalForAuth(AuthDenialReason.INVALID_TOKEN))
        assertNull(AgentSettingsProtocol.refusalForAuth(AuthDenialReason.REVOKED_TOKEN))

        val disabled = AgentSettingsProtocol.refusalForAuth(AuthDenialReason.SETTINGS_DISABLED)!!
        assertEquals(AgentSettingsProtocol.RESULT_REFUSED, disabled.resultCode)
        assertEquals("agent_settings_api_disabled", Json.parseToJsonElement(disabled.jsonBody).jsonObject["error"]!!.jsonPrimitive.content)

        val listReply =
            AgentSettingsProtocol.buildListReply(
                listableKeys = listOf("tcp_mode", "watchdog"),
                privilegedKeys = setOf("tcp_mode"),
                currentValues = mapOf("watchdog" to true),
                level = SettingsLevel.NORMAL,
            )
        assertEquals(AgentSettingsProtocol.RESULT_OK, listReply.resultCode)
        val listObj = Json.parseToJsonElement(listReply.jsonBody).jsonObject
        assertTrue(listObj["ok"]!!.jsonPrimitive.boolean)
        assertFalse(listObj["privilegedWritesAllowed"]!!.jsonPrimitive.boolean)
        assertEquals(2, listObj["settings"]!!.jsonArray.size)

        val getSecret = AgentSettingsProtocol.buildGetReply("auth_token", mapOf("auth_token" to "x"))
        assertEquals(AgentSettingsProtocol.RESULT_BAD_REQUEST, getSecret.resultCode)
        assertEquals("secret_key", Json.parseToJsonElement(getSecret.jsonBody).jsonObject["error"]!!.jsonPrimitive.content)

        val readOnlySet = AgentSettingsProtocol.planSet("watchdog", "true", "boolean", null, emptyMap(), SettingsLevel.READ)
        assertTrue(readOnlySet is SetPlan.Invalid)
        assertEquals(AgentSettingsProtocol.RESULT_REFUSED, (readOnlySet as SetPlan.Invalid).reply.resultCode)

        val normalSet = AgentSettingsProtocol.planSet("watchdog", "true", "boolean", null, mapOf("watchdog" to false), SettingsLevel.NORMAL)
        assertTrue(normalSet is SetPlan.Ready)
        val ready = normalSet as SetPlan.Ready
        assertEquals(listOf("watchdog"), ready.targetKeys)
        assertFalse(ready.trustPrivileged)
        val payloadObj = Json.parseToJsonElement(ready.importPayloadJson).jsonObject
        assertEquals("1", payloadObj["_version"]!!.jsonPrimitive.content)
        assertTrue(payloadObj["watchdog"]!!.jsonPrimitive.boolean)

        val reply =
            AgentSettingsProtocol.buildSetReply(
                ok = true,
                trustPrivileged = false,
                targetKeys = listOf("watchdog"),
                heldBackKeys = emptyList(),
                before = mapOf("watchdog" to false),
                after = mapOf("watchdog" to true),
            )
        val replyObj = Json.parseToJsonElement(reply.jsonBody).jsonObject
        assertTrue(replyObj["appliedLive"]!!.jsonPrimitive.boolean)
        assertEquals("watchdog", replyObj["changedKeys"]!!.jsonArray[0].jsonPrimitive.content)
    }
}
