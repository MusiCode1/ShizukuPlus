package af.shizuku.fork.agent

import af.shizuku.manager.ShizukuApplication
import af.shizuku.manager.ShizukuSettings
import af.shizuku.manager.ShizukuSettings.Keys
import af.shizuku.manager.receiver.SettingsReceiver
import af.shizuku.manager.utils.SettingsBackupManager
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Intent
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Characterization / contract tests for the agent settings broadcast API (LIST / GET / SET).
 *
 * Written before refactoring into `:fork:agent-core` + per-agent tokens so every JSON shape,
 * result code, secret filter, and privileged-key hold-back behavior stays locked across the move.
 * Only [configureAccess] and [send] represent the auth/wiring seam that will change intentionally.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class AgentSettingsContractTest {
    private lateinit var app: Application

    private data class BroadcastReply(
        val resultCode: Int,
        val rawData: String?,
    ) {
        val json: JSONObject get() = JSONObject(requireNotNull(rawData) { "Expected JSON resultData, got null" })
    }

    private enum class AccessLevel {
        NONE,
        READ,
        NORMAL,
        EXTENDED,
    }

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication()
        setAppContext(app)
        ShizukuSettings.initialize(app)
        ShizukuSettings
            .getPreferences()
            .edit()
            .clear()
            .commit()
        SettingsBackupManager.discardHeldBack()
    }

    @After
    fun tearDown() {
        SettingsBackupManager.discardHeldBack()
        ShizukuSettings
            .getPreferences()
            .edit()
            .clear()
            .commit()
    }

    private fun setAppContext(application: Application) {
        try {
            val field = ShizukuApplication.Companion::class.java.getDeclaredField("appContext")
            field.isAccessible = true
            field.set(ShizukuApplication.Companion, application)
            return
        } catch (_: NoSuchFieldException) {
            // Fall through to the outer-class field below.
        }
        val field = ShizukuApplication::class.java.getDeclaredField("appContext")
        field.isAccessible = true
        field.set(null, application)
    }

    private fun configureAccess(level: AccessLevel): String {
        ShizukuSettings
            .getPreferences()
            .edit()
            .putBoolean(Keys.KEY_AGENT_SETTINGS_API_ENABLED, level != AccessLevel.NONE)
            .putBoolean(Keys.KEY_AGENT_SETTINGS_READ_ONLY, level == AccessLevel.READ)
            .putBoolean(Keys.KEY_AGENT_SETTINGS_PRIVILEGED_ENABLED, level == AccessLevel.EXTENDED)
            .commit()
        return ShizukuSettings.getAuthToken()
    }

    private fun attachOrderedPendingResult(receiver: BroadcastReceiver) {
        val ctor =
            BroadcastReceiver.PendingResult::class.java.declaredConstructors
                .first { it.parameterCount >= 6 && it.parameterTypes[4] == Boolean::class.javaPrimitiveType }
        ctor.isAccessible = true
        val args: Array<Any?> =
            ctor.parameterTypes
                .mapIndexed { idx, type ->
                    val value: Any? =
                        when (type) {
                            Int::class.javaPrimitiveType -> if (idx == 0) -1 else 0
                            Boolean::class.javaPrimitiveType -> idx == 4 // ordered = true, sticky = false
                            else -> null
                        }
                    value
                }.toTypedArray()
        val pendingResult = ctor.newInstance(*args) as BroadcastReceiver.PendingResult
        BroadcastReceiver::class.java
            .getMethod("setPendingResult", BroadcastReceiver.PendingResult::class.java)
            .invoke(receiver, pendingResult)
    }

    private fun send(
        action: String,
        token: String?,
        extras: Map<String, String> = emptyMap(),
    ): BroadcastReply {
        val intent = Intent(action)
        if (token != null) intent.putExtra("auth", token)
        extras.forEach { (k, v) -> intent.putExtra(k, v) }
        val receiver = SettingsReceiver()
        attachOrderedPendingResult(receiver)
        receiver.onReceive(app, intent)
        return BroadcastReply(receiver.resultCode, receiver.resultData)
    }

    @Test
    fun authGateRejectsMissingOrWrongTokenAndAcceptsAuthPrefix() {
        val token = configureAccess(AccessLevel.READ)

        val missing = send(SettingsReceiver.ACTION_LIST, token = null)
        assertEquals(-1, missing.resultCode)
        assertNull(missing.rawData)

        val wrong = send(SettingsReceiver.ACTION_LIST, token = "wrong-token")
        assertEquals(-1, wrong.resultCode)
        assertNull(wrong.rawData)

        val prefixed = send(SettingsReceiver.ACTION_LIST, token = "auth:$token")
        assertEquals(SettingsReceiver.RESULT_OK, prefixed.resultCode)
        assertTrue(prefixed.json.getBoolean("ok"))
    }

    @Test
    fun noneLevelRefusesListGetAndSet() {
        val token = configureAccess(AccessLevel.NONE)

        for (action in listOf(SettingsReceiver.ACTION_LIST, SettingsReceiver.ACTION_GET, SettingsReceiver.ACTION_SET)) {
            val reply = send(action, token, mapOf(SettingsReceiver.EXTRA_KEY to Keys.KEY_WATCHDOG, SettingsReceiver.EXTRA_VALUE to "true"))
            assertEquals("action=$action", SettingsReceiver.RESULT_REFUSED, reply.resultCode)
            assertFalse(reply.json.getBoolean("ok"))
            assertEquals("agent_settings_api_disabled", reply.json.getString("error"))
        }
    }

    @Test
    fun readLevelAllowsListAndGetFiltersSecretsAndRefusesSet() {
        val token = configureAccess(AccessLevel.READ)
        ShizukuSettings
            .getPreferences()
            .edit()
            .putBoolean(Keys.KEY_WATCHDOG, true)
            .putString(Keys.KEY_VIRUSTOTAL_API_KEY, "vt-secret")
            .putString(Keys.KEY_SENTRY_CUSTOM_DSN, "https://secret@sentry.example/1")
            .commit()

        val listReply = send(SettingsReceiver.ACTION_LIST, token)
        assertEquals(SettingsReceiver.RESULT_OK, listReply.resultCode)
        val listJson = listReply.json
        assertTrue(listJson.getBoolean("ok"))
        assertFalse(listJson.getBoolean("privilegedWritesAllowed"))

        val settings = listJson.getJSONArray("settings")
        val byKey =
            (0 until settings.length()).associate { i ->
                val item = settings.getJSONObject(i)
                item.getString("key") to item
            }

        val watchdog = requireNotNull(byKey[Keys.KEY_WATCHDOG])
        assertFalse(watchdog.getBoolean("privileged"))
        assertFalse(watchdog.getBoolean("writable"))
        assertEquals(true, watchdog.getBoolean("value"))

        val tcpMode = requireNotNull(byKey[Keys.KEY_TCP_MODE])
        assertTrue(tcpMode.getBoolean("privileged"))
        assertFalse(tcpMode.getBoolean("writable"))

        for (hidden in listOf(
            "auth_token",
            "adbkey",
            Keys.KEY_VIRUSTOTAL_API_KEY,
            Keys.KEY_PITHUS_API_KEY,
            Keys.KEY_SENTRY_CUSTOM_DSN,
            Keys.KEY_AUTOMATION_TRUSTED_NETWORKS,
            Keys.KEY_SHADOW_BINDER_HIDDEN_PACKAGES,
            Keys.KEY_AUTOMATION_APP_PROFILES_JSON,
            Keys.KEY_REMOTE_DB_JSON,
        )) {
            assertFalse("hidden key $hidden must not be listed", byKey.containsKey(hidden))
        }

        val getExisting = send(SettingsReceiver.ACTION_GET, token, mapOf(SettingsReceiver.EXTRA_KEY to Keys.KEY_WATCHDOG))
        assertEquals(SettingsReceiver.RESULT_OK, getExisting.resultCode)
        assertTrue(getExisting.json.getBoolean("ok"))
        assertEquals(Keys.KEY_WATCHDOG, getExisting.json.getString("key"))
        assertTrue(getExisting.json.getBoolean("exists"))
        assertEquals(true, getExisting.json.getBoolean("value"))

        val getAbsent = send(SettingsReceiver.ACTION_GET, token, mapOf(SettingsReceiver.EXTRA_KEY to "nonexistent_key_xyz"))
        assertEquals(SettingsReceiver.RESULT_OK, getAbsent.resultCode)
        assertTrue(getAbsent.json.getBoolean("ok"))
        assertFalse(getAbsent.json.getBoolean("exists"))
        assertTrue(getAbsent.json.isNull("value"))

        val getMissing = send(SettingsReceiver.ACTION_GET, token)
        assertEquals(SettingsReceiver.RESULT_BAD_REQUEST, getMissing.resultCode)
        assertEquals("missing_key", getMissing.json.getString("error"))

        for (secret in listOf("auth_token", "adbkey", Keys.KEY_VIRUSTOTAL_API_KEY, Keys.KEY_SENTRY_CUSTOM_DSN)) {
            val getSecret = send(SettingsReceiver.ACTION_GET, token, mapOf(SettingsReceiver.EXTRA_KEY to secret))
            assertEquals(SettingsReceiver.RESULT_BAD_REQUEST, getSecret.resultCode)
            assertEquals("secret_key", getSecret.json.getString("error"))
            assertEquals(secret, getSecret.json.getString("key"))
        }

        val setRefused =
            send(
                SettingsReceiver.ACTION_SET,
                token,
                mapOf(SettingsReceiver.EXTRA_KEY to Keys.KEY_WATCHDOG, SettingsReceiver.EXTRA_VALUE to "false"),
            )
        assertEquals(SettingsReceiver.RESULT_REFUSED, setRefused.resultCode)
        assertEquals("read_only", setRefused.json.getString("error"))
        assertTrue(ShizukuSettings.getPreferences().getBoolean(Keys.KEY_WATCHDOG, false))
    }

    @Test
    fun normalLevelWritesRegularAndDisablesPrivilegedButHoldsBackEnablingPrivileged() {
        val token = configureAccess(AccessLevel.NORMAL)
        ShizukuSettings
            .getPreferences()
            .edit()
            .putBoolean(Keys.KEY_WATCHDOG, false)
            .putBoolean(Keys.KEY_TCP_MODE, false)
            .commit()

        val listReply = send(SettingsReceiver.ACTION_LIST, token)
        assertEquals(SettingsReceiver.RESULT_OK, listReply.resultCode)
        assertFalse(listReply.json.getBoolean("privilegedWritesAllowed"))
        val settings = listReply.json.getJSONArray("settings")
        val byKey = (0 until settings.length()).associate { i -> settings.getJSONObject(i).let { it.getString("key") to it } }
        assertTrue(requireNotNull(byKey[Keys.KEY_WATCHDOG]).getBoolean("writable"))

        // Regular key write succeeds
        val setRegular =
            send(
                SettingsReceiver.ACTION_SET,
                token,
                mapOf(
                    SettingsReceiver.EXTRA_KEY to Keys.KEY_WATCHDOG,
                    SettingsReceiver.EXTRA_VALUE to "true",
                    SettingsReceiver.EXTRA_TYPE to "boolean",
                ),
            )
        assertEquals(SettingsReceiver.RESULT_OK, setRegular.resultCode)
        val regJson = setRegular.json
        assertTrue(regJson.getBoolean("ok"))
        assertTrue(regJson.getBoolean("appliedLive"))
        assertFalse(regJson.getBoolean("privilegedWritesAllowed"))
        assertEquals(0, regJson.getJSONArray("heldBackKeys").length())
        assertEquals(listOf(Keys.KEY_WATCHDOG), regJson.getJSONArray("changedKeys").toStringList())
        assertEquals(true, regJson.getJSONObject("values").getBoolean(Keys.KEY_WATCHDOG))
        assertTrue(ShizukuSettings.getPreferences().getBoolean(Keys.KEY_WATCHDOG, false))

        // Enabling a privileged key is held back
        val enablePriv =
            send(
                SettingsReceiver.ACTION_SET,
                token,
                mapOf(
                    SettingsReceiver.EXTRA_KEY to Keys.KEY_TCP_MODE,
                    SettingsReceiver.EXTRA_VALUE to "true",
                    SettingsReceiver.EXTRA_TYPE to "boolean",
                ),
            )
        assertEquals(SettingsReceiver.RESULT_OK, enablePriv.resultCode)
        val privJson = enablePriv.json
        assertTrue(privJson.getBoolean("ok"))
        assertEquals(listOf(Keys.KEY_TCP_MODE), privJson.getJSONArray("heldBackKeys").toStringList())
        assertEquals(emptyList<String>(), privJson.getJSONArray("changedKeys").toStringList())
        assertFalse(ShizukuSettings.getPreferences().getBoolean(Keys.KEY_TCP_MODE, true))
        assertTrue("SettingsBackupManager.heldBack must be cleared after response", SettingsBackupManager.heldBack.isEmpty())

        // Disabling an already-enabled privileged key is allowed even in NORMAL level
        ShizukuSettings
            .getPreferences()
            .edit()
            .putBoolean(Keys.KEY_TCP_MODE, true)
            .commit()
        val disablePriv =
            send(
                SettingsReceiver.ACTION_SET,
                token,
                mapOf(
                    SettingsReceiver.EXTRA_KEY to Keys.KEY_TCP_MODE,
                    SettingsReceiver.EXTRA_VALUE to "false",
                    SettingsReceiver.EXTRA_TYPE to "boolean",
                ),
            )
        assertEquals(SettingsReceiver.RESULT_OK, disablePriv.resultCode)
        assertEquals(emptyList<String>(), disablePriv.json.getJSONArray("heldBackKeys").toStringList())
        assertEquals(listOf(Keys.KEY_TCP_MODE), disablePriv.json.getJSONArray("changedKeys").toStringList())
        assertFalse(ShizukuSettings.getPreferences().getBoolean(Keys.KEY_TCP_MODE, true))
    }

    @Test
    fun extendedLevelAllowsEnablingPrivilegedSettings() {
        val token = configureAccess(AccessLevel.EXTENDED)
        ShizukuSettings
            .getPreferences()
            .edit()
            .putBoolean(Keys.KEY_TCP_MODE, false)
            .commit()

        val listReply = send(SettingsReceiver.ACTION_LIST, token)
        assertEquals(SettingsReceiver.RESULT_OK, listReply.resultCode)
        assertTrue(listReply.json.getBoolean("privilegedWritesAllowed"))

        val enablePriv =
            send(
                SettingsReceiver.ACTION_SET,
                token,
                mapOf(
                    SettingsReceiver.EXTRA_KEY to Keys.KEY_TCP_MODE,
                    SettingsReceiver.EXTRA_VALUE to "true",
                    SettingsReceiver.EXTRA_TYPE to "boolean",
                ),
            )
        assertEquals(SettingsReceiver.RESULT_OK, enablePriv.resultCode)
        val json = enablePriv.json
        assertTrue(json.getBoolean("ok"))
        assertTrue(json.getBoolean("privilegedWritesAllowed"))
        assertEquals(emptyList<String>(), json.getJSONArray("heldBackKeys").toStringList())
        assertEquals(listOf(Keys.KEY_TCP_MODE), json.getJSONArray("changedKeys").toStringList())
        assertEquals(true, json.getJSONObject("values").getBoolean(Keys.KEY_TCP_MODE))
        assertTrue(ShizukuSettings.getPreferences().getBoolean(Keys.KEY_TCP_MODE, false))
    }

    @Test
    fun setValidatesForbiddenKeysBadInputsAndBatchJson() {
        val token = configureAccess(AccessLevel.NORMAL)

        for (forbidden in listOf("auth_token", "adbkey", Keys.KEY_SENTRY_CUSTOM_DSN, Keys.KEY_VIRUSTOTAL_API_KEY)) {
            val reply =
                send(
                    SettingsReceiver.ACTION_SET,
                    token,
                    mapOf(SettingsReceiver.EXTRA_KEY to forbidden, SettingsReceiver.EXTRA_VALUE to "hacked"),
                )
            assertEquals(SettingsReceiver.RESULT_BAD_REQUEST, reply.resultCode)
            assertEquals("forbidden_key", reply.json.getString("error"))
        }

        val missingVal = send(SettingsReceiver.ACTION_SET, token, mapOf(SettingsReceiver.EXTRA_KEY to Keys.KEY_WATCHDOG))
        assertEquals(SettingsReceiver.RESULT_BAD_REQUEST, missingVal.resultCode)
        assertEquals("missing_key_or_value", missingVal.json.getString("error"))

        val badInt =
            send(
                SettingsReceiver.ACTION_SET,
                token,
                mapOf(
                    SettingsReceiver.EXTRA_KEY to Keys.KEY_TCP_PORT,
                    SettingsReceiver.EXTRA_VALUE to "not-an-int",
                    SettingsReceiver.EXTRA_TYPE to "int",
                ),
            )
        assertEquals(SettingsReceiver.RESULT_BAD_REQUEST, badInt.resultCode)
        assertEquals("bad_value", badInt.json.getString("error"))
        assertNotNull(badInt.json.optString("detail"))

        val badJson = send(SettingsReceiver.ACTION_SET, token, mapOf(SettingsReceiver.EXTRA_JSON to "{not valid json"))
        assertEquals(SettingsReceiver.RESULT_BAD_REQUEST, badJson.resultCode)
        assertEquals("bad_json", badJson.json.getString("error"))

        val batchForbidden =
            send(
                SettingsReceiver.ACTION_SET,
                token,
                mapOf(SettingsReceiver.EXTRA_JSON to """{"${Keys.KEY_WATCHDOG}":true,"auth_token":"evil"}"""),
            )
        assertEquals(SettingsReceiver.RESULT_BAD_REQUEST, batchForbidden.resultCode)
        assertEquals("forbidden_key", batchForbidden.json.getString("error"))
        assertFalse(ShizukuSettings.getPreferences().contains(Keys.KEY_WATCHDOG))

        val batchValid =
            send(
                SettingsReceiver.ACTION_SET,
                token,
                mapOf(SettingsReceiver.EXTRA_JSON to """{"${Keys.KEY_WATCHDOG}":true,"${Keys.KEY_TCP_PORT}":5556}"""),
            )
        assertEquals(SettingsReceiver.RESULT_OK, batchValid.resultCode)
        assertTrue(batchValid.json.getBoolean("ok"))
        assertEquals(
            setOf(Keys.KEY_WATCHDOG, Keys.KEY_TCP_PORT),
            batchValid.json.getJSONArray("changedKeys").toStringList().toSet(),
        )
        assertEquals(5556, ShizukuSettings.getPreferences().getInt(Keys.KEY_TCP_PORT, 0))

        val unknownAction = send("af.shizuku.manager.action.settings.UNKNOWN", token)
        assertEquals(SettingsReceiver.RESULT_BAD_REQUEST, unknownAction.resultCode)
        assertEquals("unknown_action", unknownAction.json.getString("error"))
    }

    private fun org.json.JSONArray.toStringList(): List<String> = (0 until length()).map { getString(it) }
}
