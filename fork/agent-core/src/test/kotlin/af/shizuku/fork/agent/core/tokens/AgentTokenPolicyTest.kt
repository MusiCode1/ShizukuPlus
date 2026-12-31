package af.shizuku.fork.agent.core.tokens

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AgentTokenPolicyTest {
    private val hashA = "a".repeat(64)
    private val hashB = "b".repeat(64)

    @Test
    fun normalizeTokenCandidateStripsWhitespaceQuotesAndAuthPrefix() {
        assertNull(AgentTokenPolicy.normalizeTokenCandidate(null))
        assertNull(AgentTokenPolicy.normalizeTokenCandidate("   "))
        assertNull(AgentTokenPolicy.normalizeTokenCandidate("auth:   "))
        assertEquals("tok123", AgentTokenPolicy.normalizeTokenCandidate("  \"auth: tok123\"  "))
        assertEquals("tok123", AgentTokenPolicy.normalizeTokenCandidate("tok123"))
    }

    @Test
    fun createRenameUpdateRevokeAndTouchLifecycle() {
        val created =
            AgentTokenPolicy.createToken(
                existing = emptyList(),
                id = "tok-1",
                name = "  Claude Desktop  ",
                tokenHash = hashA.uppercase(),
                permissions = AgentPermissions(SettingsLevel.READ, ScriptsAccess.OFF),
                nowMs = 1_000L,
            )
        assertEquals(1, created.size)
        assertEquals("Claude Desktop", created[0].name)
        assertEquals(hashA, created[0].tokenHash)
        assertTrue(created[0].isActive)
        assertNull(created[0].lastUsedAtMs)

        // Duplicate id or hash rejected
        assertThrows(IllegalArgumentException::class.java) {
            AgentTokenPolicy.createToken(created, "tok-1", "Other", hashB, AgentPermissions(), 2_000L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            AgentTokenPolicy.createToken(created, "tok-2", "Other", hashA, AgentPermissions(), 2_000L)
        }

        val renamed = AgentTokenPolicy.renameToken(created, "tok-1", "Codex CLI")
        assertEquals("Codex CLI", renamed[0].name)

        val updated =
            AgentTokenPolicy.updatePermissions(
                renamed,
                "tok-1",
                AgentPermissions(SettingsLevel.NORMAL, ScriptsAccess.FREE),
            )
        assertEquals(SettingsLevel.NORMAL, updated[0].permissions.settings)
        assertEquals(ScriptsAccess.FREE, updated[0].permissions.scripts)

        val touched = AgentTokenPolicy.touchLastUsed(updated, "tok-1", 5_000L)
        assertEquals(5_000L, touched[0].lastUsedAtMs)

        val revoked = AgentTokenPolicy.revokeToken(touched, "tok-1", 9_000L)
        assertFalse(revoked[0].isActive)
        assertEquals(9_000L, revoked[0].revokedAtMs)

        // Idempotent revoke keeps original timestamp; editing revoked fails
        val revokedAgain = AgentTokenPolicy.revokeToken(revoked, "tok-1", 10_000L)
        assertEquals(9_000L, revokedAgain[0].revokedAtMs)
        assertThrows(IllegalArgumentException::class.java) {
            AgentTokenPolicy.updatePermissions(revoked, "tok-1", AgentPermissions(SettingsLevel.EXTENDED))
        }
    }

    @Test
    fun authorizeEnforcesPerTokenPermissionsAndRevocation() {
        var tokens =
            AgentTokenPolicy.createToken(
                existing = emptyList(),
                id = "t-read",
                name = "Reader",
                tokenHash = hashA,
                permissions = AgentPermissions(SettingsLevel.READ, ScriptsAccess.OFF),
                nowMs = 1_000L,
            )
        tokens =
            AgentTokenPolicy.createToken(
                existing = tokens,
                id = "t-scripts",
                name = "Scripter",
                tokenHash = hashB,
                permissions = AgentPermissions(SettingsLevel.NONE, ScriptsAccess.FREE),
                nowMs = 2_000L,
            )

        assertEquals(
            AuthDecision.Denied(AuthDenialReason.MISSING_TOKEN),
            AgentTokenPolicy.authorize(tokens, null, AgentCapability.SETTINGS_LIST),
        )
        assertEquals(
            AuthDecision.Denied(AuthDenialReason.INVALID_TOKEN),
            AgentTokenPolicy.authorize(tokens, "c".repeat(64), AgentCapability.SETTINGS_LIST),
        )

        val readAllowed = AgentTokenPolicy.authorize(tokens, hashA, AgentCapability.SETTINGS_GET)
        assertTrue(readAllowed is AuthDecision.Allowed)
        assertEquals("t-read", (readAllowed as AuthDecision.Allowed).token.id)

        assertEquals(
            AuthDecision.Denied(AuthDenialReason.SETTINGS_READ_ONLY),
            AgentTokenPolicy.authorize(tokens, hashA, AgentCapability.SETTINGS_SET),
        )
        assertEquals(
            AuthDecision.Denied(AuthDenialReason.SCRIPTS_DISABLED),
            AgentTokenPolicy.authorize(tokens, hashA, AgentCapability.SCRIPTS_LIST),
        )

        assertEquals(
            AuthDecision.Denied(AuthDenialReason.SETTINGS_DISABLED),
            AgentTokenPolicy.authorize(tokens, hashB, AgentCapability.SETTINGS_LIST),
        )
        val scriptAllowed = AgentTokenPolicy.authorize(tokens, hashB, AgentCapability.SCRIPTS_SAVE)
        assertTrue(scriptAllowed is AuthDecision.Allowed)

        val afterRevoke = AgentTokenPolicy.revokeToken(tokens, "t-read", 3_000L)
        assertEquals(
            AuthDecision.Denied(AuthDenialReason.REVOKED_TOKEN),
            AgentTokenPolicy.authorize(afterRevoke, hashA, AgentCapability.SETTINGS_LIST),
        )
        assertTrue(AgentTokenPolicy.authorize(afterRevoke, hashB, AgentCapability.SCRIPTS_LIST) is AuthDecision.Allowed)
    }

    @Test
    fun codecRoundTripsRecords() {
        val tokens =
            AgentTokenPolicy.createToken(
                existing = emptyList(),
                id = "t1",
                name = "Agent 1",
                tokenHash = hashA,
                permissions = AgentPermissions(SettingsLevel.EXTENDED, ScriptsAccess.FREE),
                nowMs = 123_456L,
            )
        val encoded = AgentTokenCodec.encode(tokens)
        assertEquals(tokens, AgentTokenCodec.decode(encoded))
        assertEquals(emptyList<AgentTokenRecord>(), AgentTokenCodec.decode(""))
    }
}
