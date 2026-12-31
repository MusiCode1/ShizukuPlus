package af.shizuku.fork.agent

import af.shizuku.fork.agent.core.tokens.AgentPermissions
import af.shizuku.fork.agent.core.tokens.AgentTokenPolicy
import af.shizuku.fork.agent.core.tokens.ScriptsAccess
import af.shizuku.fork.agent.core.tokens.SettingsLevel
import af.shizuku.fork.agent.io.TokenCrypto
import af.shizuku.fork.agent.io.TokenStore
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class TokenStoreTest {
    @Test
    fun storePersistsAtomicallyWithoutRawSecretAndSurvivesCorruptInput(
        @TempDir dir: File,
    ) {
        val file = File(dir, "fork_agent_tokens.json")
        val store = TokenStore(file)
        assertEquals(emptyList<Any>(), store.load())

        val raw = TokenCrypto.generateRawToken()
        val hash = TokenCrypto.sha256Hex(raw)
        store.update { current ->
            AgentTokenPolicy.createToken(
                existing = current,
                id = "tok-1",
                name = "Laptop Claude",
                tokenHash = hash,
                permissions = AgentPermissions(SettingsLevel.NORMAL, ScriptsAccess.FREE),
                nowMs = 42_000L,
            )
        }

        val onDisk = file.readText(Charsets.UTF_8)
        assertFalse(onDisk.contains(raw), "Raw token must never be written to disk")
        assertTrue(onDisk.contains(hash))
        assertFalse(File(dir, "fork_agent_tokens.json.tmp").exists())

        val loaded = store.load()
        assertEquals(1, loaded.size)
        assertEquals("Laptop Claude", loaded[0].name)
        assertEquals(ScriptsAccess.FREE, loaded[0].permissions.scripts)

        file.writeText("{corrupted")
        assertEquals(emptyList<Any>(), store.load())
    }
}
