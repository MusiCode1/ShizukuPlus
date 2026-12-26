package af.shizuku.manager.receiver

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
            accessTitle = "ACCESS_TITLE",
            levelLabel = "LEVEL_LABEL",
            levelDescription = "LEVEL_DESC",
            guideWithoutToken = "GUIDE_NO_TOKEN",
            guideWithToken = "GUIDE_WITH_TOKEN",
        )

    private val sampleActions =
        listOf(
            AgentPromptBuilder.ActionSpec(
                component = "moe.shizuku.privileged.api/af.shizuku.manager.receiver.ManualStartReceiver",
                action = "moe.shizuku.privileged.api.START",
            ),
            AgentPromptBuilder.ActionSpec(
                component = "moe.shizuku.privileged.api/af.shizuku.manager.receiver.SettingsReceiver",
                action = SettingsReceiver.ACTION_GET,
                params = "--es key watchdog",
            ),
        )

    @Test
    fun quoteForShellWrapsAndEscapesSingleQuotes() {
        assertEquals("'abc+/=123'", AgentPromptBuilder.quoteForShell("abc+/=123"))
        assertEquals("'a'\\''b'", AgentPromptBuilder.quoteForShell("a'b"))
    }

    @Test
    fun promptWithoutTokenOmitsAuthAssignmentAndUsesNoTokenCopy() {
        val text =
            AgentPromptBuilder.build(
                asPrompt = true,
                level = AgentAccess.NORMAL,
                actions = sampleActions,
                strings = sampleStrings,
                token = null,
            )

        assertTrue(text.contains("INTRO_NO_TOKEN"))
        assertFalse(text.contains("INTRO_WITH_TOKEN"))
        assertTrue(text.contains("READ_RULES"))
        assertTrue(text.contains("WRITE_RULES"))
        assertTrue(text.contains("GUIDE_NO_TOKEN"))
        assertFalse(text.contains("AUTH="))
        assertTrue(text.contains("--es auth \"\$AUTH\""))
    }

    @Test
    fun promptWithTokenIncludesShellSafeAuthAssignment() {
        val text =
            AgentPromptBuilder.build(
                asPrompt = true,
                level = AgentAccess.READ,
                actions = sampleActions,
                strings = sampleStrings,
                token = "  base64+/='token==  ",
            )

        assertTrue(text.contains("INTRO_WITH_TOKEN"))
        assertFalse(text.contains("INTRO_NO_TOKEN"))
        assertTrue(text.contains("READ_RULES"))
        assertFalse(text.contains("WRITE_RULES"))
        assertTrue(text.contains("GUIDE_WITH_TOKEN"))
        assertTrue(text.contains("AUTH='base64+/='\\''token=='"))
        assertTrue(text.contains("am broadcast -n moe.shizuku.privileged.api/af.shizuku.manager.receiver.SettingsReceiver"))
    }

    @Test
    fun guideOnlyOmitsPromptPreambleAndRespectsBlankToken() {
        val withoutToken =
            AgentPromptBuilder.build(
                asPrompt = false,
                level = AgentAccess.SERVICE,
                actions = sampleActions.take(1),
                strings = sampleStrings,
                token = "   ",
            )
        assertFalse(withoutToken.contains("INTRO_"))
        assertFalse(withoutToken.contains("READ_RULES"))
        assertFalse(withoutToken.contains("AUTH="))
        assertTrue(withoutToken.contains("GUIDE_NO_TOKEN"))

        val withToken =
            AgentPromptBuilder.build(
                asPrompt = false,
                level = AgentAccess.SERVICE,
                actions = sampleActions.take(1),
                strings = sampleStrings,
                token = "tok123",
            )
        assertFalse(withToken.contains("INTRO_"))
        assertTrue(withToken.contains("GUIDE_WITH_TOKEN"))
        assertTrue(withToken.contains("AUTH='tok123'"))
    }
}
