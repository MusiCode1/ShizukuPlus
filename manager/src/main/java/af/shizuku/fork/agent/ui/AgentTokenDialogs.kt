package af.shizuku.fork.agent.ui

import af.shizuku.fork.agent.ForkAgentModule
import af.shizuku.fork.agent.core.scripts.ScriptRecord
import af.shizuku.fork.agent.core.tokens.AgentPermissions
import af.shizuku.fork.agent.core.tokens.AgentTokenRecord
import af.shizuku.fork.agent.core.tokens.ScriptsAccess
import af.shizuku.fork.agent.core.tokens.SettingsLevel
import af.shizuku.fork.agent.io.TokenCrypto
import af.shizuku.manager.R
import af.shizuku.manager.databinding.ForkAgentTokenCreatedDialogBinding
import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout

internal object AgentTokenDialogs {
    fun showCreateOrEdit(
        context: Context,
        existing: AgentTokenRecord?,
        onSave: (name: String, permissions: AgentPermissions) -> Unit,
    ) {
        val density = context.resources.displayMetrics.density
        val dp = { v: Int -> (v * density).toInt() }

        val container =
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(20), dp(12), dp(20), dp(4))
            }

        val nameInput =
            TextInputEditText(context).apply {
                setText(existing?.name.orEmpty())
                isSingleLine = true
            }
        val nameLayout =
            TextInputLayout(context).apply {
                hint = context.getString(R.string.fork_agent_name_hint)
                addView(nameInput)
            }
        container.addView(nameLayout)

        val settingsHeader =
            TextView(context).apply {
                setText(R.string.fork_agent_settings_section)
                setPadding(0, dp(16), 0, dp(6))
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            }
        container.addView(settingsHeader)

        val radioGroup = RadioGroup(context)
        val levels = SettingsLevel.entries
        val currentLevel = existing?.permissions?.settings ?: SettingsLevel.NORMAL
        val radioIds = mutableMapOf<Int, SettingsLevel>()
        levels.forEach { level ->
            val rb =
                RadioButton(context).apply {
                    id = View.generateViewId()
                    text =
                        context.getString(ForkAgentModule.settingsLabelRes(level)) +
                        "\n" +
                        context.getString(ForkAgentModule.settingsInfoRes(level))
                    setPadding(dp(8), dp(6), dp(8), dp(6))
                }
            radioIds[rb.id] = level
            radioGroup.addView(rb)
            if (level == currentLevel) radioGroup.check(rb.id)
        }
        container.addView(radioGroup)

        val scriptsRow =
            LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(0, dp(14), 0, dp(4))
            }
        val scriptsLabels =
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(12) }
            }
        scriptsLabels.addView(
            TextView(context).apply {
                setText(R.string.fork_agent_scripts_switch)
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            },
        )
        scriptsLabels.addView(
            TextView(context).apply {
                setText(R.string.fork_agent_scripts_switch_info)
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                alpha = 0.75f
            },
        )
        val scriptsSwitch =
            MaterialSwitch(context).apply {
                isChecked = existing?.permissions?.scripts == ScriptsAccess.FREE
                contentDescription = context.getString(R.string.fork_agent_scripts_switch)
            }
        scriptsRow.addView(scriptsLabels)
        scriptsRow.addView(scriptsSwitch)
        scriptsRow.setOnClickListener { scriptsSwitch.toggle() }
        container.addView(scriptsRow)

        val scroll = ScrollView(context).apply { addView(container) }
        val dialog =
            MaterialAlertDialogBuilder(context)
                .setTitle(if (existing == null) R.string.fork_agent_create_title else R.string.fork_agent_edit_title)
                .setView(scroll)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, null)
                .create()

        dialog.setOnShowListener {
            dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                val name = nameInput.text?.toString()?.trim().orEmpty()
                if (name.isEmpty()) {
                    nameLayout.error = context.getString(R.string.fork_agent_name_required)
                    return@setOnClickListener
                }
                nameLayout.error = null
                val chosenLevel = radioIds[radioGroup.checkedRadioButtonId] ?: SettingsLevel.NONE
                val chosenScripts = if (scriptsSwitch.isChecked) ScriptsAccess.FREE else ScriptsAccess.OFF
                val perms = AgentPermissions(settings = chosenLevel, scripts = chosenScripts)
                if (!perms.hasAnyAccess) {
                    Toast.makeText(context, R.string.fork_agent_permission_required, Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }

                val newlyElevated =
                    (chosenLevel == SettingsLevel.EXTENDED && existing?.permissions?.settings != SettingsLevel.EXTENDED) ||
                        (chosenScripts == ScriptsAccess.FREE && existing?.permissions?.scripts != ScriptsAccess.FREE)
                if (newlyElevated) {
                    MaterialAlertDialogBuilder(context)
                        .setTitle(R.string.fork_agent_confirm_high_title)
                        .setMessage(R.string.fork_agent_confirm_high_message)
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(android.R.string.ok) { _, _ ->
                            dialog.dismiss()
                            onSave(name, perms)
                        }.show()
                } else {
                    dialog.dismiss()
                    onSave(name, perms)
                }
            }
        }
        dialog.show()
    }

    fun showCreatedOnce(
        context: Context,
        name: String,
        rawToken: String,
        permissions: AgentPermissions,
    ) {
        val binding = ForkAgentTokenCreatedDialogBinding.inflate(LayoutInflater.from(context))
        binding.tokenValueText.setText(rawToken)
        binding.tokenValueText.keyListener = null

        val copyTokenOnly = {
            if (TokenCrypto.copyToClipboard(context, rawToken, sensitive = true)) {
                Toast.makeText(context, R.string.fork_agent_copied_token, Toast.LENGTH_SHORT).show()
            }
        }
        binding.tokenFieldLayout.setEndIconOnClickListener { copyTokenOnly() }
        binding.copyTokenOnly.setOnClickListener { copyTokenOnly() }

        binding.copyPromptWithToken.setOnClickListener {
            val prompt = ForkAgentModule.buildPrompt(context, permissions, rawToken = rawToken)
            if (TokenCrypto.copyToClipboard(context, prompt, sensitive = true)) {
                Toast.makeText(context, R.string.fork_agent_copied_prompt_with_token, Toast.LENGTH_SHORT).show()
            }
        }
        binding.copyPromptWithoutToken.setOnClickListener {
            val prompt = ForkAgentModule.buildPrompt(context, permissions, rawToken = null)
            if (TokenCrypto.copyToClipboard(context, prompt, sensitive = false)) {
                Toast.makeText(context, R.string.fork_agent_copied_prompt_without_token, Toast.LENGTH_SHORT).show()
            }
        }

        MaterialAlertDialogBuilder(context)
            .setTitle(context.getString(R.string.fork_agent_created_title) + " · " + name)
            .setView(binding.root)
            .setCancelable(false)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    fun showRevoke(
        context: Context,
        record: AgentTokenRecord,
        associatedAutoRunScripts: List<ScriptRecord>,
        onConfirm: (disableScripts: Boolean) -> Unit,
    ) {
        val density = context.resources.displayMetrics.density
        val dp = { v: Int -> (v * density).toInt() }

        val builder =
            MaterialAlertDialogBuilder(context)
                .setTitle(context.getString(R.string.fork_agent_revoke_title, record.name))
                .setNegativeButton(android.R.string.cancel, null)

        if (associatedAutoRunScripts.isEmpty()) {
            builder
                .setMessage(R.string.fork_agent_revoke_message)
                .setPositiveButton(R.string.fork_agent_revoke) { _, _ -> onConfirm(false) }
                .show()
            return
        }

        val container =
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(24), dp(12), dp(24), dp(4))
            }
        container.addView(
            TextView(context).apply {
                setText(R.string.fork_agent_revoke_message)
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            },
        )
        val titlesList = associatedAutoRunScripts.joinToString("\n") { "• ${it.title}" }
        container.addView(
            TextView(context).apply {
                text = context.getString(R.string.fork_agent_revoke_scripts_header, titlesList)
                setPadding(0, dp(12), 0, dp(8))
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            },
        )
        val disableCheck =
            CheckBox(context).apply {
                setText(R.string.fork_agent_revoke_disable_scripts)
                isChecked = true
            }
        container.addView(disableCheck)

        builder
            .setView(container)
            .setPositiveButton(R.string.fork_agent_revoke) { _, _ -> onConfirm(disableCheck.isChecked) }
            .show()
    }
}
