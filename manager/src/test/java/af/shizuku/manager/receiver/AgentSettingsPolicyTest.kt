package af.shizuku.manager.receiver

import af.shizuku.manager.ShizukuSettings
import org.json.JSONArray
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AgentSettingsPolicyTest {
    @Test
    fun existingPermissionsAndReadOnlyAreResolvedConservatively() {
        assertEquals(AgentAccess.SERVICE, AgentAccess.resolve(false, false, true))
        assertEquals(AgentAccess.NORMAL, AgentAccess.resolve(true, false, false))
        assertEquals(AgentAccess.EXTENDED, AgentAccess.resolve(true, false, true))
        for (privileged in listOf(false, true)) {
            val level = AgentAccess.resolve(true, true, privileged)
            assertEquals(AgentAccess.READ, level)
            assertFalse(level.canWrite)
        }
        assertFalse(AgentAccess.SERVICE.canWrite)
        assertTrue(AgentAccess.NORMAL.canWrite)
        assertTrue(AgentAccess.EXTENDED.canWrite)
    }

    @Test
    fun neverSettableKeysAreForbidden() {
        assertTrue(AgentSettingsPolicy.isForbiddenSetKey(ShizukuSettings.Keys.KEY_AGENT_SETTINGS_READ_ONLY))
        assertTrue(AgentSettingsPolicy.isForbiddenSetKey(ShizukuSettings.Keys.KEY_AGENT_SETTINGS_API_ENABLED))
        assertTrue(AgentSettingsPolicy.isForbiddenSetKey(ShizukuSettings.Keys.KEY_AGENT_SETTINGS_PRIVILEGED_ENABLED))
        assertTrue(AgentSettingsPolicy.isForbiddenSetKey("auth_token"))
        assertTrue(AgentSettingsPolicy.isForbiddenSetKey("adbkey"))

        assertFalse(AgentSettingsPolicy.isForbiddenSetKey(ShizukuSettings.Keys.KEY_TCP_MODE))
        assertFalse(AgentSettingsPolicy.isForbiddenSetKey("watchdog"))
    }

    @Test
    fun secretKeysAreNeverReadOrListed() {
        assertTrue(AgentSettingsPolicy.isSecretKey("auth_token"))
        assertTrue(AgentSettingsPolicy.isSecretKey("adbkey"))
        assertTrue(AgentSettingsPolicy.isSecretKey(ShizukuSettings.Keys.KEY_VIRUSTOTAL_API_KEY))
        assertTrue(AgentSettingsPolicy.isSecretKey(ShizukuSettings.Keys.KEY_PITHUS_API_KEY))
        assertFalse(AgentSettingsPolicy.isSecretKey("tcp_mode"))
        assertFalse(AgentSettingsPolicy.isSecretKey("watchdog"))
    }

    @Test
    fun listingIncludesControlsButOmitsPrivateValuesAndDatabaseCache() {
        val keys = AgentSettingsPolicy.listableKeys()
        assertTrue("watchdog" in keys)
        assertTrue("agent_settings_api_enabled" in keys)
        assertFalse("remote_db_json" in keys)
        assertEquals(keys.distinct().sorted(), keys)
        for (key in listOf("automation_trusted_networks", "shadow_binder_hidden_packages", "virustotal_api_key", "automation_app_profiles_json")) {
            assertFalse(key in keys)
            assertTrue(AgentSettingsPolicy.isSecretKey(key))
            assertTrue(AgentSettingsPolicy.isForbiddenSetKey(key))
        }
    }

    @Test
    fun booleanParsingUsesExistingTypeAndExplicitType() {
        assertEquals(true, AgentSettingsPolicy.parseSingleValue("k", "true", null, false))
        assertEquals(false, AgentSettingsPolicy.parseSingleValue("k", "false", null, true))
        assertEquals(true, AgentSettingsPolicy.parseSingleValue("k", "1", "bool", null))
        assertEquals(false, AgentSettingsPolicy.parseSingleValue("k", "FALSE", "BOOLEAN", null))
        // A string setting that happens to store "true" stays a string when its existing value is a String.
        assertEquals("true", AgentSettingsPolicy.parseSingleValue("k", "true", null, "old"))

        assertThrows(IllegalArgumentException::class.java) {
            AgentSettingsPolicy.parseSingleValue("k", "yes-please", "boolean", null)
        }
    }

    @Test
    fun numericAndStringTypesParseAndRejectGarbage() {
        assertEquals(42, AgentSettingsPolicy.parseSingleValue("k", " 42 ", "int", null))
        assertEquals(7L, AgentSettingsPolicy.parseSingleValue("k", "7", null, 1L))
        assertEquals(1.5f, AgentSettingsPolicy.parseSingleValue("k", "1.5", null, 0.5f))
        assertEquals("123", AgentSettingsPolicy.parseSingleValue("k", "123", null, null))

        assertThrows(IllegalArgumentException::class.java) {
            AgentSettingsPolicy.parseSingleValue("k", "4.5", "int", null)
        }
        assertThrows(IllegalArgumentException::class.java) {
            AgentSettingsPolicy.parseSingleValue("k", "abc", null, 5)
        }
        assertThrows(IllegalArgumentException::class.java) {
            AgentSettingsPolicy.parseSingleValue("k", "x", "unknown_type", null)
        }
    }

    @Test
    fun stringSetsParseJsonArrayOrCommaSeparatedAndSerializeBackToArray() {
        val fromJson = AgentSettingsPolicy.parseSingleValue("k", """["a","b","a"]""", null, setOf("old")) as List<*>
        assertEquals(listOf("a", "b", "a"), fromJson)
        val arr = AgentSettingsPolicy.toJsonValue(fromJson) as JSONArray
        assertEquals(3, arr.length())
        assertEquals("a", arr.getString(0))

        val csv = AgentSettingsPolicy.parseSingleValue("k", "one,two", "strings", null)
        assertEquals(listOf("one", "two"), csv)
        assertEquals(emptyList<String>(), AgentSettingsPolicy.parseSingleValue("k", "", "strings", null))
    }

    @Test
    fun privilegedSettingValuesKeepTheirTypeForImport() {
        // SettingsBackupManager holds back Boolean true and non-empty String on PRIVILEGED_KEYS;
        // passing them through typed keeps that guard working for single-key SET.
        assertEquals(true, AgentSettingsPolicy.parseSingleValue(ShizukuSettings.Keys.KEY_TCP_MODE, "true", null, false))
        assertEquals("/system/bin/su", AgentSettingsPolicy.parseSingleValue("custom_su_path", "/system/bin/su", null, ""))
    }
}
