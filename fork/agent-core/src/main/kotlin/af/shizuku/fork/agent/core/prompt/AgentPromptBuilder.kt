package af.shizuku.fork.agent.core.prompt

import af.shizuku.fork.agent.core.scripts.AgentScriptsPolicy
import af.shizuku.fork.agent.core.settings.AgentSettingsProtocol
import af.shizuku.fork.agent.core.tokens.AgentPermissions

object AgentPromptBuilder {
    data class ActionSpec(
        val component: String,
        val action: String,
        val params: String = "",
    )

    data class CopyStrings(
        val promptIntroWithoutToken: String,
        val promptIntroWithToken: String,
        val promptRead: String,
        val promptWrite: String,
        val promptScripts: String,
        val accessTitle: String,
        val levelLabel: String,
        val levelDescription: String,
        val scriptsLabel: String,
        val guideWithoutToken: String,
        val guideWithToken: String,
    )

    fun quoteForShell(value: String): String = "'${value.replace("'", "'\\''")}'"

    fun defaultActions(
        applicationId: String,
        permissions: AgentPermissions,
    ): List<ActionSpec> {
        val settingsComponent = "$applicationId/af.shizuku.fork.agent.receiver.AgentSettingsReceiver"
        val scriptsComponent = "$applicationId/af.shizuku.fork.agent.receiver.AgentScriptsReceiver"
        val actions = mutableListOf<ActionSpec>()
        if (permissions.settings.canRead) {
            actions += ActionSpec(settingsComponent, AgentSettingsProtocol.ACTION_LIST)
            actions += ActionSpec(settingsComponent, AgentSettingsProtocol.ACTION_GET, "--es key watchdog")
        }
        if (permissions.settings.canWrite) {
            actions +=
                ActionSpec(
                    settingsComponent,
                    AgentSettingsProtocol.ACTION_SET,
                    "--es key watchdog --es value true --es type boolean",
                )
        }
        if (permissions.scripts.canAccess) {
            actions += ActionSpec(scriptsComponent, AgentScriptsPolicy.ACTION_LIST)
            actions += ActionSpec(scriptsComponent, AgentScriptsPolicy.ACTION_GET, "--es id 1")
            actions +=
                ActionSpec(
                    scriptsComponent,
                    AgentScriptsPolicy.ACTION_SAVE,
                    "--es title \"My script\" --es script_base64 \"<BASE64>\" --es auto_run true",
                )
            actions += ActionSpec(scriptsComponent, AgentScriptsPolicy.ACTION_DISABLE, "--es id 1")
            actions += ActionSpec(scriptsComponent, AgentScriptsPolicy.ACTION_DELETE, "--es id 1")
        }
        return actions
    }

    fun build(
        asPrompt: Boolean,
        permissions: AgentPermissions,
        actions: List<ActionSpec>,
        strings: CopyStrings,
        token: String?,
    ): String {
        val cleanToken = token?.trim()?.takeIf { it.isNotEmpty() }
        return buildString {
            if (asPrompt) {
                appendLine(if (cleanToken != null) strings.promptIntroWithToken else strings.promptIntroWithoutToken)
                if (permissions.settings.canRead) appendLine(strings.promptRead)
                if (permissions.settings.canWrite) appendLine(strings.promptWrite)
                if (permissions.scripts.canAccess) appendLine(strings.promptScripts)
                appendLine()
                appendLine(strings.accessTitle)
            }
            appendLine(strings.levelLabel)
            appendLine(strings.levelDescription)
            appendLine(strings.scriptsLabel)
            appendLine(if (cleanToken != null) strings.guideWithToken else strings.guideWithoutToken)
            if (cleanToken != null) {
                appendLine("AUTH=${quoteForShell(cleanToken)}")
            }
            actions.forEach {
                appendLine(
                    "am broadcast -n ${it.component} -a ${it.action} --es auth \"\$AUTH\" ${it.params}".trimEnd(),
                )
            }
        }
    }
}
