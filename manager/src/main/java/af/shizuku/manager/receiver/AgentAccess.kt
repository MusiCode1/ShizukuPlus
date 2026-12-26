package af.shizuku.manager.receiver

import af.shizuku.manager.R
import af.shizuku.manager.ShizukuSettings
import af.shizuku.manager.ShizukuSettings.Keys
import android.content.Context
import com.google.android.material.dialog.MaterialAlertDialogBuilder

internal enum class AgentAccess(val label: Int, val description: Int, val canWrite: Boolean) {
    SERVICE(R.string.agent_service, R.string.agent_service_info, false),
    READ(R.string.agent_read, R.string.agent_read_info, false),
    NORMAL(R.string.agent_normal, R.string.agent_normal_info, true),
    EXTENDED(R.string.agent_extended, R.string.agent_extended_info, true),
    ;

    companion object {
        fun resolve(enabled: Boolean, readOnly: Boolean, privileged: Boolean): AgentAccess =
            when {
                !enabled -> SERVICE
                readOnly -> READ
                privileged -> EXTENDED
                else -> NORMAL
            }

        fun current(): AgentAccess =
            resolve(
                ShizukuSettings.isAgentSettingsApiEnabled(),
                ShizukuSettings.getPreferences()?.getBoolean(Keys.KEY_AGENT_SETTINGS_READ_ONLY, false) == true,
                ShizukuSettings.isAgentSettingsPrivilegedEnabled(),
            )

        fun choose(context: Context, refresh: () -> Unit) {
            fun save(level: AgentAccess) {
                ShizukuSettings.getPreferences().edit()
                    .putBoolean(Keys.KEY_AGENT_SETTINGS_API_ENABLED, level != SERVICE)
                    .putBoolean(Keys.KEY_AGENT_SETTINGS_READ_ONLY, level == READ)
                    .putBoolean(Keys.KEY_AGENT_SETTINGS_PRIVILEGED_ENABLED, level == EXTENDED)
                    .apply()
                refresh()
            }

            val levels = values()
            val options = levels.map { context.getString(it.label) }.toTypedArray()
            MaterialAlertDialogBuilder(context)
                .setTitle(R.string.agent_access_title)
                .setSingleChoiceItems(options, current().ordinal) { dialog, index ->
                    dialog.dismiss()
                    val level = levels[index]
                    if (level == EXTENDED && current() != EXTENDED) {
                        MaterialAlertDialogBuilder(context)
                            .setTitle(R.string.agent_confirm)
                            .setMessage(R.string.agent_warning)
                            .setPositiveButton(android.R.string.ok) { _, _ -> save(level) }
                            .setNegativeButton(android.R.string.cancel, null)
                            .show()
                    } else {
                        save(level)
                    }
                }.setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }
}
