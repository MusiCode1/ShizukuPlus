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
import af.shizuku.manager.receiver.AgentPromptBuilder
import af.shizuku.manager.receiver.SettingsReceiver
import af.shizuku.manager.utils.EnvironmentUtils
import af.shizuku.manager.utils.IconStyleHelper
import af.shizuku.manager.utils.sensitivePlainText
import android.content.ClipData
import android.content.ClipboardManager
import android.content.res.ColorStateList
import android.os.Build
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.color.MaterialColors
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

                    layout.setEndIconOnClickListener { btn ->
                        val btnContext = btn.context
                        if (
                            // Marked sensitive: the fields carry the automation token.
                            runCatching {
                                btnContext
                                    .getSystemService(ClipboardManager::class.java)
                                    .setPrimaryClip(sensitivePlainText("Shizuku+", input.text ?: ""))
                            }.isSuccess &&
                            Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2
                        ) {
                            Toast
                                .makeText(
                                    btnContext,
                                    btnContext.getString(R.string.toast_copied_to_clipboard),
                                    Toast.LENGTH_SHORT,
                                ).show()
                        }
                    }
                }

                val chipToAction =
                    mapOf(
                        R.id.chipStart to actions[0],
                        R.id.chipStop to actions[1],
                        R.id.chipList to actions[2],
                        R.id.chipGet to actions[3],
                        R.id.chipSet to actions[4],
                    )
                var selected = actions.first()

                fun refreshCopyLabels() {
                    val includeToken = includeTokenSwitch.isChecked
                    copyPrompt.setText(
                        if (includeToken) R.string.agent_prompt_copy_with_token else R.string.agent_prompt_copy,
                    )
                    copyGuide.setText(
                        if (includeToken) R.string.agent_copy_with_token else R.string.agent_copy,
                    )
                }

                fun refresh() {
                    val level = AgentAccess.current()
                    val isExtended = level == AgentAccess.EXTENDED

                    actionEditText.setText(selected.action)
                    targetEditText.setText(selected.component)
                    paramsLayout.isVisible = selected.params.isNotEmpty()
                    paramsEditText.setText(selected.params)
                    actionStatusCard.isVisible = !selected.allowed(level)
                    actionStatus.setText(R.string.agent_blocked)

                    levelValue.setText(level.label)
                    levelInfo.setText(level.description)

                    val cardBg =
                        MaterialColors.getColor(
                            levelCard,
                            if (isExtended) {
                                com.google.android.material.R.attr.colorErrorContainer
                            } else {
                                com.google.android.material.R.attr.colorSurfaceContainerHigh
                            },
                        )
                    val primaryText =
                        MaterialColors.getColor(
                            levelCard,
                            if (isExtended) {
                                com.google.android.material.R.attr.colorOnErrorContainer
                            } else {
                                com.google.android.material.R.attr.colorOnSurface
                            },
                        )
                    val secondaryText =
                        MaterialColors.getColor(
                            levelCard,
                            if (isExtended) {
                                com.google.android.material.R.attr.colorOnErrorContainer
                            } else {
                                com.google.android.material.R.attr.colorOnSurfaceVariant
                            },
                        )
                    val iconTint =
                        MaterialColors.getColor(
                            levelCard,
                            if (isExtended) {
                                com.google.android.material.R.attr.colorOnErrorContainer
                            } else {
                                androidx.appcompat.R.attr.colorPrimary
                            },
                        )

                    val buttonBg =
                        MaterialColors.getColor(
                            chooseLevel,
                            if (isExtended) {
                                androidx.appcompat.R.attr.colorError
                            } else {
                                com.google.android.material.R.attr.colorSecondaryContainer
                            },
                        )
                    val buttonFg =
                        MaterialColors.getColor(
                            chooseLevel,
                            if (isExtended) {
                                com.google.android.material.R.attr.colorOnError
                            } else {
                                com.google.android.material.R.attr.colorOnSecondaryContainer
                            },
                        )

                    levelCard.setCardBackgroundColor(cardBg)
                    levelIcon.setImageResource(
                        if (isExtended) R.drawable.ic_warning_24 else R.drawable.ic_shield_24,
                    )
                    levelIcon.imageTintList = ColorStateList.valueOf(iconTint)
                    levelTitle.setTextColor(secondaryText)
                    levelValue.setTextColor(primaryText)
                    levelInfo.setTextColor(primaryText)
                    levelSharedNote.setTextColor(secondaryText)
                    chooseLevel.backgroundTintList = ColorStateList.valueOf(buttonBg)
                    chooseLevel.setTextColor(buttonFg)
                    refreshCopyLabels()
                }
                refresh()

                actionChipGroup.setOnCheckedStateChangeListener { _, checkedIds ->
                    val action = checkedIds.firstOrNull()?.let(chipToAction::get) ?: return@setOnCheckedStateChangeListener
                    selected = action
                    refresh()
                }

                includeTokenRow.setOnClickListener {
                    includeTokenSwitch.toggle()
                }
                includeTokenSwitch.setOnCheckedChangeListener { _, _ ->
                    refreshCopyLabels()
                }

                manualToggle.setOnClickListener {
                    val expand = !manualContent.isVisible
                    manualContent.isVisible = expand
                    manualChevron.rotation = if (expand) 180f else 0f
                }

                chooseLevel.setOnClickListener { AgentAccess.choose(context) { refresh() } }

                fun copyInstructions(asPrompt: Boolean) {
                    val level = AgentAccess.current()
                    val includeToken = includeTokenSwitch.isChecked
                    val liveToken = extrasEditText.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                    val tokenToEmbed = if (includeToken) liveToken else null
                    val allowedSpecs =
                        actions
                            .filter { it.allowed(level) }
                            .map { AgentPromptBuilder.ActionSpec(it.component, it.action, it.params) }
                    val guide =
                        AgentPromptBuilder.build(
                            asPrompt = asPrompt,
                            level = level,
                            actions = allowedSpecs,
                            strings =
                                AgentPromptBuilder.CopyStrings(
                                    promptIntroWithoutToken = context.getString(R.string.agent_prompt_intro),
                                    promptIntroWithToken = context.getString(R.string.agent_prompt_intro_with_token),
                                    promptRead = context.getString(R.string.agent_prompt_read),
                                    promptWrite = context.getString(R.string.agent_prompt_write),
                                    accessTitle = context.getString(R.string.agent_access_title),
                                    levelLabel = context.getString(level.label),
                                    levelDescription = context.getString(level.description),
                                    guideWithoutToken = context.getString(R.string.agent_guide),
                                    guideWithToken = context.getString(R.string.agent_guide_with_token),
                                ),
                            token = tokenToEmbed,
                        )
                    val clip =
                        if (tokenToEmbed != null) {
                            sensitivePlainText("Shizuku+", guide)
                        } else {
                            ClipData.newPlainText("Shizuku+", guide)
                        }
                    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
                    val message =
                        when {
                            asPrompt && tokenToEmbed != null -> R.string.agent_prompt_copied_with_token
                            asPrompt -> R.string.agent_prompt_copied
                            tokenToEmbed != null -> R.string.agent_copied_with_token
                            else -> R.string.agent_copied
                        }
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
                ViewCompat.setOnApplyWindowInsetsListener(sheetBinding.scrollView) { v, insets ->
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
