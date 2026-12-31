package af.shizuku.fork.agent

import af.shizuku.fork.agent.core.scripts.AgentScriptsPolicy
import af.shizuku.fork.agent.core.scripts.ScriptRecord
import af.shizuku.fork.agent.core.settings.AgentSettingsProtocol
import af.shizuku.fork.agent.core.tokens.AgentPermissions
import af.shizuku.fork.agent.core.tokens.AgentTokenPolicy
import af.shizuku.fork.agent.core.tokens.ScriptsAccess
import af.shizuku.fork.agent.core.tokens.SettingsLevel
import af.shizuku.fork.agent.io.AuditLogAdapter
import af.shizuku.fork.agent.io.ScriptsAdapter
import af.shizuku.fork.agent.io.ScriptsBackend
import af.shizuku.fork.agent.io.SettingsAdapter
import af.shizuku.fork.agent.io.TokenCrypto
import af.shizuku.fork.agent.io.TokenStore
import af.shizuku.fork.agent.receiver.AgentAuthGate
import af.shizuku.fork.agent.receiver.AgentScriptsReceiver
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Intent
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class AgentScriptsReceiverTest {
    private lateinit var app: Application
    private lateinit var tempDir: File
    private lateinit var tokenStore: TokenStore
    private lateinit var fakeBackend: InMemoryScriptsBackend
    private lateinit var scriptsAdapter: ScriptsAdapter
    private var nowMs = 10_000L

    private class InMemoryScriptsBackend : ScriptsBackend {
        private var nextId = 1L
        val items = mutableListOf<ScriptRecord>()

        override suspend fun getAll(): List<ScriptRecord> = items.toList()

        override suspend fun save(
            id: Long?,
            title: String,
            script: String,
            autoRun: Boolean,
        ): Long =
            if (id == null) {
                val createdId = nextId++
                items += ScriptRecord(createdId, title, script, autoRun, 100L, 100L)
                createdId
            } else {
                val idx = items.indexOfFirst { it.id == id }
                val prev = items[idx]
                items[idx] = prev.copy(title = title, script = script, autoRun = autoRun, updatedAtMs = 200L)
                id
            }

        override suspend fun delete(record: ScriptRecord) {
            items.removeAll { it.id == record.id }
        }
    }

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication()
        tempDir = File(app.cacheDir, "agent-scripts-${System.nanoTime()}").apply { mkdirs() }
        tokenStore = TokenStore(File(tempDir, "tokens.json"))
        fakeBackend = InMemoryScriptsBackend()
        scriptsAdapter = ScriptsAdapter(fakeBackend, File(tempDir, "scripts_meta.json"))
        val clock = { nowMs }
        ForkAgentModule.runtimeOverrideForTesting =
            ForkAgentModule.AgentRuntime(
                tokenStore = tokenStore,
                authGate = AgentAuthGate(tokenStore, clock),
                settingsAdapter = SettingsAdapter(),
                scriptsAdapter = scriptsAdapter,
                auditLog = AuditLogAdapter(),
                clockMs = clock,
            )
    }

    @After
    fun tearDown() {
        ForkAgentModule.runtimeOverrideForTesting = null
        tempDir.deleteRecursively()
    }

    private fun issueToken(
        name: String,
        scripts: ScriptsAccess,
    ): Pair<String, String> {
        val id = TokenCrypto.generateId()
        val raw = TokenCrypto.generateRawToken()
        tokenStore.update {
            AgentTokenPolicy.createToken(
                existing = it,
                id = id,
                name = name,
                tokenHash = TokenCrypto.sha256Hex(raw),
                permissions = AgentPermissions(SettingsLevel.NONE, scripts),
                nowMs = nowMs,
            )
        }
        return id to raw
    }

    private fun send(
        action: String,
        token: String,
        extras: Map<String, String> = emptyMap(),
    ): Pair<Int, JSONObject> {
        val intent = Intent(action).apply {
            putExtra("auth", token)
            extras.forEach { (k, v) -> putExtra(k, v) }
        }
        val receiver = AgentScriptsReceiver()
        val ctor =
            BroadcastReceiver.PendingResult::class.java.declaredConstructors
                .first { it.parameterCount >= 6 && it.parameterTypes[4] == Boolean::class.javaPrimitiveType }
        ctor.isAccessible = true
        val args: Array<Any?> =
            ctor.parameterTypes
                .mapIndexed { idx, type ->
                    val v: Any? =
                        when (type) {
                            Int::class.javaPrimitiveType -> if (idx == 0) -1 else 0
                            Boolean::class.javaPrimitiveType -> idx == 4
                            else -> null
                        }
                    v
                }.toTypedArray()
        BroadcastReceiver::class.java
            .getMethod("setPendingResult", BroadcastReceiver.PendingResult::class.java)
            .invoke(receiver, ctor.newInstance(*args))
        receiver.onReceive(app, intent)
        return receiver.resultCode to JSONObject(receiver.resultData!!)
    }

    @Test
    fun scriptsPermissionOffIsRefused() {
        val (_, noScriptsToken) = issueToken("SettingsOnly", ScriptsAccess.OFF)
        val (code, json) = send(AgentScriptsPolicy.ACTION_LIST, noScriptsToken)
        assertEquals(AgentSettingsProtocol.RESULT_REFUSED, code)
        assertFalse(json.getBoolean("ok"))
        assertEquals("agent_scripts_disabled", json.getString("error"))
    }

    @Test
    fun fullCrudLifecycleRecordsAttributionAndPreviousVersionBackups() {
        val (tokenId, token) = issueToken("ScriptAgent", ScriptsAccess.FREE)

        // SAVE (create)
        val (createCode, createJson) =
            send(
                AgentScriptsPolicy.ACTION_SAVE,
                token,
                mapOf(
                    AgentScriptsPolicy.EXTRA_TITLE to "Start sshd",
                    AgentScriptsPolicy.EXTRA_SCRIPT_BASE64 to "ZWNobyB2MQ==", // "echo v1"
                    AgentScriptsPolicy.EXTRA_AUTO_RUN to "true",
                ),
            )
        assertEquals(AgentSettingsProtocol.RESULT_OK, createCode)
        assertTrue(createJson.getBoolean("ok"))
        assertTrue(createJson.getBoolean("created"))
        assertFalse(createJson.getBoolean("backedUpPrevious"))
        val scriptId = createJson.getLong("id")

        // Verify attribution for revoke UI
        val associated =
            AgentScriptsPolicy.scriptsAssociatedWithToken(
                tokenId = tokenId,
                scripts = fakeBackend.items,
                meta = scriptsAdapter.loadMeta(),
            )
        assertEquals(listOf(scriptId), associated.map { it.id })

        // LIST & GET
        val (_, listJson) = send(AgentScriptsPolicy.ACTION_LIST, token)
        val firstItem = listJson.getJSONArray("scripts").getJSONObject(0)
        assertTrue(firstItem.getBoolean("managedByAgent"))
        assertEquals("ScriptAgent", firstItem.getString("managedByTokenName"))

        val (_, getJson) = send(AgentScriptsPolicy.ACTION_GET, token, mapOf(AgentScriptsPolicy.EXTRA_ID to "$scriptId"))
        assertEquals("echo v1", getJson.getJSONObject("script").getString("script"))

        // SAVE (update) backs up previous version
        nowMs += 1_000L
        val (_, updateJson) =
            send(
                AgentScriptsPolicy.ACTION_SAVE,
                token,
                mapOf(
                    AgentScriptsPolicy.EXTRA_ID to "$scriptId",
                    AgentScriptsPolicy.EXTRA_SCRIPT_BASE64 to "ZWNobyB2Mg==", // "echo v2"
                ),
            )
        assertFalse(updateJson.getBoolean("created"))
        assertTrue(updateJson.getBoolean("backedUpPrevious"))
        assertEquals("echo v2", fakeBackend.items.single().script)
        assertEquals("echo v1", scriptsAdapter.loadMeta().backups.last().script)

        // DISABLE auto-run
        nowMs += 1_000L
        val (_, disableJson) = send(AgentScriptsPolicy.ACTION_DISABLE, token, mapOf(AgentScriptsPolicy.EXTRA_ID to "$scriptId"))
        assertTrue(disableJson.getBoolean("changed"))
        assertFalse(fakeBackend.items.single().autoRun)

        // DELETE backs up and removes attribution
        nowMs += 1_000L
        val (_, deleteJson) = send(AgentScriptsPolicy.ACTION_DELETE, token, mapOf(AgentScriptsPolicy.EXTRA_ID to "$scriptId"))
        assertTrue(deleteJson.getBoolean("deleted"))
        assertTrue(fakeBackend.items.isEmpty())
        assertTrue(scriptsAdapter.loadMeta().attributions.isEmpty())
        assertEquals("delete", scriptsAdapter.loadMeta().backups.last().reason)
        assertEquals("echo v2", scriptsAdapter.loadMeta().backups.last().script)
    }
}
