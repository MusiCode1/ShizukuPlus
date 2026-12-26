package af.shizuku.manager.receiver

internal object AgentPromptBuilder {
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
        val accessTitle: String,
        val levelLabel: String,
        val levelDescription: String,
        val guideWithoutToken: String,
        val guideWithToken: String,
    )

    fun quoteForShell(value: String): String = "'${value.replace("'", "'\\''")}'"

    fun build(
        asPrompt: Boolean,
        level: AgentAccess,
        actions: List<ActionSpec>,
        strings: CopyStrings,
        token: String?,
    ): String {
        val cleanToken = token?.trim()?.takeIf { it.isNotEmpty() }
        return buildString {
            if (asPrompt) {
                appendLine(
                    if (cleanToken != null) {
                        strings.promptIntroWithToken
                    } else {
                        strings.promptIntroWithoutToken
                    },
                )
                if (level != AgentAccess.SERVICE) appendLine(strings.promptRead)
                if (level.canWrite) appendLine(strings.promptWrite)
                appendLine()
                appendLine(strings.accessTitle)
            }
            appendLine(strings.levelLabel)
            appendLine(strings.levelDescription)
            appendLine(
                if (cleanToken != null) {
                    strings.guideWithToken
                } else {
                    strings.guideWithoutToken
                },
            )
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
