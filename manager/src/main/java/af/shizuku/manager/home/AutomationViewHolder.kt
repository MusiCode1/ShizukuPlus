package af.shizuku.manager.home

import af.shizuku.manager.BuildConfig
import af.shizuku.manager.R
import af.shizuku.manager.ShizukuSettings
import af.shizuku.manager.databinding.HomeAutomationBinding
import af.shizuku.manager.databinding.HomeAutomationBottomSheetBinding
import af.shizuku.manager.databinding.HomeItemContainerBinding
import af.shizuku.manager.ktx.findActivity
import af.shizuku.manager.ktx.startWithSceneTransition
import af.shizuku.manager.ktx.toHtml
import af.shizuku.manager.receiver.AgentAccess
import af.shizuku.manager.receiver.SettingsReceiver
import af.shizuku.manager.utils.EnvironmentUtils
import af.shizuku.manager.utils.IconStyleHelper
import android.os.Build
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import rikka.html.text.HtmlCompat
import rikka.recyclerview.BaseViewHolder
import rikka.recyclerview.BaseViewHolder.Creator

class AutomationViewHolder(
    private val binding: HomeAutomationBinding,
    private val containerBinding: HomeItemContainerBinding,
) : BaseViewHolder<Any?>(containerBinding.root) {
    companion object {
        val CREATOR =
            Creator<Any> { inflater: LayoutInflater, parent: ViewGroup? ->
                val outer = HomeItemContainerBinding.inflate(inflater, parent, false)
                val inner = HomeAutomationBinding.inflate(inflater, outer.cardContent, true)
                AutomationViewHolder(inner, outer)
            }
    }

    private data class Field(
        val layout: TextInputLayout,
        val input: TextInputEditText,
        val initText: String,
    )

    private val originalIcon = binding.icon.drawable

    init {
        HomeEditMode.bindCardGestures(containerBinding, this)
        binding.buttonProfiles.setOnClickListener { v ->
            val activity = v.context.findActivity<android.app.Activity>() ?: return@setOnClickListener
            activity.startWithSceneTransition(
                android.content.Intent(activity, af.shizuku.manager.automation.AppProfilesActivity::class.java),
            )
        }
        binding.button1.setOnClickListener { v ->
            val context = v.context
            val authToken =
                af.shizuku.manager.ShizukuSettings
                    .getAuthToken()
            val encryptedToken =
                af.shizuku.manager.utils.IntentCrypto
                    .encrypt(authToken)
            // If AndroidKeyStore is unavailable (restricted OEMs such as Vivo), fall back to the
            // raw plaintext token.  AuthenticatedReceiver / ShellRequestHandlerActivity already
            // accept both encrypted (bare base64) and raw-plaintext values via constant-time
            // MessageDigest comparison, so this graceful degradation is safe.
            if (encryptedToken == null) {
                Toast.makeText(context, R.string.home_automation_token_encrypt_failed, Toast.LENGTH_SHORT).show()
            }

            val sheetBinding =
                HomeAutomationBottomSheetBinding.inflate(
                    LayoutInflater.from(context),
                )

            // The extrasLayout already has app:prefixText="auth: " in the layout XML, so we do NOT
            // add the "auth:" prefix to the EditText value here — doing so would double-prefix the
            // visible text (users see "auth:  auth:<base64>") and, more critically, the copied
            // value "auth:<base64>" would survive the "auth:" stripping in AuthenticatedReceiver
            // but leave "auth:<base64>" fed into Base64.decode(), which fails on the ":"  character
            // — meaning every encrypted token silently falls back to a plaintext comparison that
            // can never match (base64 ≠ raw token), producing "Invalid auth token" (#467).
            //
            // Showing just the base64 (or raw token) in the field keeps the visual display correct
            // (prefix "auth: " + base64 body) and makes the copied value exactly what
            // AuthenticatedReceiver / ShellRequestHandlerActivity / BinderRequestReceiver expect:
            // either a bare base64 blob that decrypts to the stored token, or the raw plaintext
            // token on devices where AndroidKeyStore is unavailable.
            val extrasValue = encryptedToken ?: authToken

            sheetBinding.apply {
                val actions = intentActions()
                val fields =
                    listOf(
                        Field(actionLayout, actionEditText, ""),
                        Field(packageLayout, packageEditText, context.packageName),
                        Field(targetLayout, targetEditText, ""),
                        Field(paramsLayout, paramsEditText, ""),
                        Field(extrasLayout, extrasEditText, extrasValue),
                    )

                fields.forEach { (layout, input, initText) ->
                    input.setText(initText)
                    input.setKeyListener(null)

                    layout.setEndIconOnClickListener { v ->
                        val context = v.context
                        if (
                            // Marked sensitive: the fields carry the automation token.
                            runCatching {
                                context
                                    .getSystemService(android.content.ClipboardManager::class.java)
                                    .setPrimaryClip(
                                        af.shizuku.manager.utils
                                            .sensitivePlainText("Shizuku+", input.text ?: ""),
                                    )
                            }.isSuccess &&
                            Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2
                        ) {
                            Toast
                                .makeText(
                                    context,
                                    context.getString(R.string.toast_copied_to_clipboard),
                                    Toast.LENGTH_SHORT,
                                ).show()
                        }
                    }
                }

                var selected = actions.first()
                fun refresh() {
                    val level = AgentAccess.current()
                    chooseAction.text = context.getString(selected.title) + " · " + selected.action.substringAfterLast('.')
                    actionEditText.setText(selected.action)
                    targetEditText.setText(selected.component)
                    paramsLayout.isVisible = selected.params.isNotEmpty()
                    paramsEditText.setText(selected.params)
                    actionStatus.isVisible = !selected.allowed(level)
                    actionStatus.setText(R.string.agent_blocked)
                    chooseLevel.text = context.getString(R.string.agent_access_title) + " · " + context.getString(level.label)
                    levelInfo.text = context.getString(level.description) + "\n" + context.getString(R.string.agent_shared)
                }
                refresh()
                chooseAction.setOnClickListener {
                    MaterialAlertDialogBuilder(context)
                        .setTitle(R.string.agent_choose)
                        .setItems(actions.map { context.getString(it.title) + " · " + it.action.substringAfterLast('.') }.toTypedArray()) { _, i ->
                            selected = actions[i]
                            refresh()
                        }.show()
                }
                chooseLevel.setOnClickListener { AgentAccess.choose(context) { refresh() } }
                fun copyInstructions(asPrompt: Boolean) {
                    val level = AgentAccess.current()
                    val guide = buildString {
                        if (asPrompt) {
                            appendLine(context.getString(R.string.agent_prompt_intro))
                            if (level != AgentAccess.SERVICE) appendLine(context.getString(R.string.agent_prompt_read))
                            if (level.canWrite) appendLine(context.getString(R.string.agent_prompt_write))
                            appendLine()
                            appendLine(context.getString(R.string.agent_access_title))
                        }
                        appendLine(context.getString(level.label))
                        appendLine(context.getString(level.description))
                        appendLine(context.getString(R.string.agent_guide))
                        actions.filter { it.allowed(level) }.forEach {
                            appendLine("am broadcast -n ${it.component} -a ${it.action} --es auth \"\$AUTH\" ${it.params}".trimEnd())
                        }
                    }
                    context.getSystemService(android.content.ClipboardManager::class.java)
                        .setPrimaryClip(android.content.ClipData.newPlainText("Shizuku+", guide))
                    val message = if (asPrompt) R.string.agent_prompt_copied else R.string.agent_copied
                    Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                }
                copyPrompt.setOnClickListener { copyInstructions(true) }
                copyGuide.setOnClickListener { copyInstructions(false) }
                extrasLayout.setStartIconOnClickListener {
                    MaterialAlertDialogBuilder(context)
                        .setTitle(R.string.home_automation_regenerate_token)
                        .setMessage(R.string.home_automation_regenerate_token_message)
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(android.R.string.ok, { _, _ ->
                            val newToken = ShizukuSettings.generateAuthToken()
                            val newEncryptedToken =
                                af.shizuku.manager.utils.IntentCrypto
                                    .encrypt(newToken)
                            if (newEncryptedToken == null) {
                                // AndroidKeyStore unavailable: show a warning but still populate the
                                // field with the raw token so the automation can be saved and used.
                                Toast.makeText(context, R.string.home_automation_token_encrypt_failed, Toast.LENGTH_SHORT).show()
                                extrasEditText.setText(newToken)
                            } else {
                                // As with the initial display, set only the base64 body — the
                                // extrasLayout prefixText already supplies the visual "auth: " label.
                                extrasEditText.setText(newEncryptedToken)
                            }
                        })
                        .show()
                }
            }

            BottomSheetDialog(context).apply {
                setContentView(sheetBinding.root)
                ViewCompat.setOnApplyWindowInsetsListener(sheetBinding.root) { v, insets ->
                    val nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
                    v.updatePadding(bottom = (24 * context.resources.displayMetrics.density).toInt() + nav.bottom)
                    insets
                }
                show()
            }
        }

        if (
            Build.VERSION.SDK_INT < Build.VERSION_CODES.R &&
            !EnvironmentUtils.isTelevision() &&
            !EnvironmentUtils.isRootAvailableNow()
        ) {
            binding.text2.apply {
                isVisible = true
                text =
                    context
                        .getString(R.string.home_automation_description_device_restriction, "adb tcpip 5555")
                        .toHtml(HtmlCompat.FROM_HTML_OPTION_TRIM_WHITESPACE)
            }
        }
    }

    override fun onBind() {
        HomeEditMode.applyOverlay(containerBinding)
        IconStyleHelper.applyToCardIcon(binding.icon, originalIcon, "home_automation")
    }

    private data class IntentAction(
        val title: Int,
        val action: String,
        val receiver: String,
        val params: String = "",
    ) {
        val component get() = "${BuildConfig.APPLICATION_ID}/af.shizuku.manager.receiver.$receiver"

        fun allowed(level: AgentAccess): Boolean =
            when (action) {
                SettingsReceiver.ACTION_SET -> level.canWrite
                SettingsReceiver.ACTION_GET, SettingsReceiver.ACTION_LIST -> level != AgentAccess.SERVICE
                else -> true
            }
    }

    private fun intentActions() =
        listOf(
            IntentAction(R.string.start, "${BuildConfig.APPLICATION_ID}.START", "ManualStartReceiver"),
            IntentAction(R.string.stop, "${BuildConfig.APPLICATION_ID}.STOP", "ManualStopReceiver"),
            IntentAction(R.string.agent_list, SettingsReceiver.ACTION_LIST, "SettingsReceiver"),
            IntentAction(R.string.agent_get, SettingsReceiver.ACTION_GET, "SettingsReceiver", "--es key watchdog"),
            IntentAction(R.string.agent_set, SettingsReceiver.ACTION_SET, "SettingsReceiver", "--es key watchdog --es value true --es type boolean"),
        )
}
