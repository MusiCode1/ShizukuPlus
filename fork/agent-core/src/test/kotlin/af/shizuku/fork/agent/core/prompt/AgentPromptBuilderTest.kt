package af.shizuku.fork.agent.core.prompt

import af.shizuku.fork.agent.core.scripts.AgentScriptsPolicy
import af.shizuku.fork.agent.core.settings.AgentSettingsProtocol
import af.shizuku.fork.agent.core.tokens.AgentPermissions
import af.shizuku.fork.agent.core.tokens.ScriptsAccess
import af.shizuku.fork.agent.core.tokens.SettingsLevel
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AgentPromptBuilderTest {
    private val sampleStrings =
        AgentPromptBuilder.CopyStrings(
            promptIntroWithoutToken = "INTRO_NO_TOKEN",
            promptIntroWithToken = "INTRO_WITH_TOKEN",
            promptRead = "READ_RULES",
            promptWrite = "WRITE_RULES",
            promptScripts = "SCRIPTS_RULES",
            accessTitle = "ACCESS_TITLE",
            levelLabel = "LEVEL_LABEL",
            levelDescription = "LEVEL_DESC",
            scriptsLabel = "SCRIPTS_LABEL",
            guideWithoutToken = "GUIDE_NO_TOKEN",
            guideWithToken = "GUIDE_WITH_TOKEN",
        )

    @Test
    fun quoteForShellWrapsAndEscapesSingleQuotes() {
        assertEquals("'abc+/=123'", AgentPromptBuilder.quoteForShell("abc+/=123"))
        assertEquals("'a'\\''b'", AgentPromptBuilder.quoteForShell("a'b"))
    }

    @Test
    fun defaultActionsMatchExactPermissionMatrix() {
        val readOnly =
            AgentPromptBuilder.defaultActions(
                "moe.shizuku.privileged.api",
                AgentPermissions(SettingsLevel.READ, ScriptsAccess.OFF),
            )
        assertEquals(
            listOf(AgentSettingsProtocol.ACTION_LIST, AgentSettingsProtocol.ACTION_GET),
            readOnly.map { it.action },
        )

        val scriptsOnly =
            AgentPromptBuilder.defaultActions(
                "moe.shizuku.privileged.api",
                AgentPermissions(SettingsLevel.NONE, ScriptsAccess.FREE),
            )
        assertEquals(
            listOf(
                AgentScriptsPolicy.ACTION_LIST,
                AgentScriptsPolicy.ACTION_GET,
                AgentScriptsPolicy.ACTION_SAVE,
                AgentScriptsPolicy.ACTION_DISABLE,
                AgentScriptsPolicy.ACTION_DELETE,
            ),
            scriptsOnly.map { it.action },
        )
    }

    @Test
    fun buildPromptIncludesRulesAndOptionalTokenSafely() {
        val perms = AgentPermissions(SettingsLevel.NORMAL, ScriptsAccess.FREE)
        val actions = AgentPromptBuilder.defaultActions("moe.shizuku.privileged.api", perms)

        val withoutToken =
            AgentPromptBuilder.build(
                asPrompt = true,
                permissions = perms,
                actions = actions,
                strings = sampleStrings,
                token = null,
            )
        assertTrue(withoutToken.contains("INTRO_NO_TOKEN"))
        assertTrue(withoutToken.contains("READ_RULES"))
        assertTrue(withoutToken.contains("WRITE_RULES"))
        assertTrue(withoutToken.contains("SCRIPTS_RULES"))
        assertFalse(withoutToken.contains("AUTH="))

        val withToken =
            AgentPromptBuilder.build(
                asPrompt = true,
                permissions = perms,
                actions = actions,
                strings = sampleStrings,
                token = "tok'secret",
            )
        assertTrue(withToken.contains("INTRO_WITH_TOKEN"))
        assertTrue(withToken.contains("AUTH='tok'\\''secret'"))
        assertTrue(withToken.contains("AgentSettingsReceiver"))
        assertTrue(withToken.contains("AgentScriptsReceiver"))
    }
}
