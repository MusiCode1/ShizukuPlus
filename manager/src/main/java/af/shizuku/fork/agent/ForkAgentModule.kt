package af.shizuku.fork.agent

import af.shizuku.fork.agent.core.prompt.AgentPromptBuilder
import af.shizuku.fork.agent.core.scripts.AgentScriptsPolicy
import af.shizuku.fork.agent.core.tokens.AgentPermissions
import af.shizuku.fork.agent.core.tokens.SettingsLevel
import af.shizuku.fork.agent.io.AuditLogAdapter
import af.shizuku.fork.agent.io.RoomScriptsBackend
import af.shizuku.fork.agent.io.ScriptsAdapter
import af.shizuku.fork.agent.io.SettingsAdapter
import af.shizuku.fork.agent.io.TokenStore
import af.shizuku.fork.agent.receiver.AgentAuthGate
import af.shizuku.fork.agent.ui.AgentAccessActivity
import af.shizuku.manager.BuildConfig
import af.shizuku.manager.R
import android.content.Context
import android.content.Intent
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.VisibleForTesting
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton

/**
 * Single composition root for the `agent-access` fork module.
 * Creates all I/O adapters and exposes narrow entry points for the minimal upstream seams.
 */
object ForkAgentModule {
    const val PREF_KEY_AGENT_ACCESS = "fork_agent_access"

    class AgentRuntime(
        val tokenStore: TokenStore,
        val authGate: AgentAuthGate,
        val settingsAdapter: SettingsAdapter,
        val scriptsAdapter: ScriptsAdapter,
        val auditLog: AuditLogAdapter,
        val clockMs: () -> Long,
    )

    @Volatile
    private var cachedRuntime: AgentRuntime? = null

    @VisibleForTesting
    @Volatile
    internal var runtimeOverrideForTesting: AgentRuntime? = null

    fun runtime(context: Context): AgentRuntime {
        runtimeOverrideForTesting?.let { return it }
        cachedRuntime?.let { return it }
        return synchronized(this) {
            runtimeOverrideForTesting?.let { return it }
            cachedRuntime?.let { return it }
            val app = context.applicationContext
            val clock: () -> Long = { System.currentTimeMillis() }
            val store = TokenStore(TokenStore.defaultFile(app))
            val created =
                AgentRuntime(
                    tokenStore = store,
                    authGate = AgentAuthGate(store, clock),
                    settingsAdapter = SettingsAdapter(),
                    scriptsAdapter = ScriptsAdapter(RoomScriptsBackend(app), ScriptsAdapter.defaultMetaFile(app)),
                    auditLog = AuditLogAdapter(),
                    clockMs = clock,
                )
            cachedRuntime = created
            created
        }
    }

    fun openAccessScreen(context: Context) {
        val intent = Intent(context, AgentAccessActivity::class.java)
        if (context !is android.app.Activity) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    fun attachSettingsPreference(fragment: PreferenceFragmentCompat) {
        val context = fragment.context ?: return
        if (fragment.findPreference<Preference>(PREF_KEY_AGENT_ACCESS) != null) return
        val anchor = fragment.findPreference<Preference>("allow_automation_plugin")
        val parent = anchor?.parent ?: fragment.preferenceScreen ?: return
        val pref =
            Preference(context).apply {
                key = PREF_KEY_AGENT_ACCESS
                isPersistent = false
                setTitle(R.string.fork_agent_title)
                setIcon(R.drawable.ic_code_24)
                if (anchor != null) order = anchor.order
                setOnPreferenceClickListener {
                    openAccessScreen(context)
                    true
                }
            }
        parent.addPreference(pref)
        refreshSettingsPreference(fragment)
    }

    fun refreshSettingsPreference(fragment: PreferenceFragmentCompat) {
        val context = fragment.context ?: return
        val pref = fragment.findPreference<Preference>(PREF_KEY_AGENT_ACCESS) ?: return
        val activeCount = runtime(context).tokenStore.load().count { it.isActive }
        pref.summary =
            when (activeCount) {
                0 -> context.getString(R.string.fork_agent_summary_none)
                1 -> context.getString(R.string.fork_agent_summary_one)
                else -> context.getString(R.string.fork_agent_summary_count, activeCount)
            }
    }

    fun attachIntentsSheetEntry(
        sheetRoot: ViewGroup,
        dialog: BottomSheetDialog,
    ) {
        val container = sheetRoot.getChildAt(0) as? LinearLayout ?: return
        val context = sheetRoot.context
        val button =
            MaterialButton(
                context,
                null,
                com.google.android.material.R.attr.materialButtonTonalStyle,
            ).apply {
                layoutParams =
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    )
                minHeight = (48 * resources.displayMetrics.density).toInt()
                setText(R.string.fork_agent_intents_button)
                setIconResource(R.drawable.ic_shield_24)
                iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
                setOnClickListener {
                    dialog.dismiss()
                    openAccessScreen(context)
                }
            }
        container.addView(button)
    }

    fun decorateSnippetRow(
        titleView: TextView,
        scriptId: Long,
    ) {
        val context = titleView.context
        val attr = AgentScriptsPolicy.attributionFor(scriptId, runtime(context).scriptsAdapter.loadMeta()) ?: return
        val badge = context.getString(R.string.fork_agent_script_badge, attr.lastEditedByTokenName)
        val current = titleView.text?.toString().orEmpty()
        if (badge !in current) {
            titleView.text = "$current · $badge"
        }
    }

    fun buildPrompt(
        context: Context,
        permissions: AgentPermissions,
        rawToken: String?,
    ): String {
        val actions = AgentPromptBuilder.defaultActions(BuildConfig.APPLICATION_ID, permissions)
        val strings =
            AgentPromptBuilder.CopyStrings(
                promptIntroWithoutToken = context.getString(R.string.fork_agent_prompt_intro_without_token),
                promptIntroWithToken = context.getString(R.string.fork_agent_prompt_intro_with_token),
                promptRead = context.getString(R.string.fork_agent_prompt_read),
                promptWrite = context.getString(R.string.fork_agent_prompt_write),
                promptScripts = context.getString(R.string.fork_agent_prompt_scripts),
                accessTitle = context.getString(R.string.fork_agent_title),
                levelLabel = context.getString(settingsLabelRes(permissions.settings)),
                levelDescription = context.getString(settingsInfoRes(permissions.settings)),
                scriptsLabel =
                    context.getString(
                        if (permissions.scripts.canAccess) R.string.fork_agent_scripts_on else R.string.fork_agent_scripts_off,
                    ),
                guideWithoutToken = context.getString(R.string.fork_agent_guide_without_token),
                guideWithToken = context.getString(R.string.fork_agent_guide_with_token),
            )
        return AgentPromptBuilder.build(
            asPrompt = true,
            permissions = permissions,
            actions = actions,
            strings = strings,
            token = rawToken,
        )
    }

    fun settingsLabelRes(level: SettingsLevel): Int =
        when (level) {
            SettingsLevel.NONE -> R.string.fork_agent_settings_none
            SettingsLevel.READ -> R.string.fork_agent_settings_read
            SettingsLevel.NORMAL -> R.string.fork_agent_settings_normal
            SettingsLevel.EXTENDED -> R.string.fork_agent_settings_extended
        }

    fun settingsInfoRes(level: SettingsLevel): Int =
        when (level) {
            SettingsLevel.NONE -> R.string.fork_agent_settings_none_info
            SettingsLevel.READ -> R.string.fork_agent_settings_read_info
            SettingsLevel.NORMAL -> R.string.fork_agent_settings_normal_info
            SettingsLevel.EXTENDED -> R.string.fork_agent_settings_extended_info
        }
}
