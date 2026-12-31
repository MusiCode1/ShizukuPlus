package af.shizuku.fork.agent.io

import af.shizuku.fork.agent.core.settings.AgentSettingsPolicy
import af.shizuku.manager.ShizukuSettings
import af.shizuku.manager.utils.SettingsBackupManager
import android.content.Context
import java.lang.reflect.Modifier

data class SettingsWriteOutcome(
    val ok: Boolean,
    val heldBackKeys: List<String>,
    val after: Map<String, Any?>,
)

class SettingsAdapter {
    fun readAll(): Map<String, Any?>? = ShizukuSettings.getPreferences()?.all

    fun listableKeys(): List<String> {
        val declared =
            ShizukuSettings.Keys::class.java.fields
                .filter { Modifier.isStatic(it.modifiers) && it.type == String::class.java }
                .map { it.get(null) as String }
        return AgentSettingsPolicy.filterListableKeys(declared)
    }

    fun privilegedKeys(): Set<String> = SettingsBackupManager.PRIVILEGED_KEYS.keys

    fun importAndApply(
        context: Context,
        payloadJson: String,
        trustPrivileged: Boolean,
    ): SettingsWriteOutcome {
        val ok =
            SettingsBackupManager.importAndCommit(
                context,
                payloadJson,
                trustPrivileged = trustPrivileged,
            )
        val heldKeys = SettingsBackupManager.heldBack.keys.toList()
        if (heldKeys.isNotEmpty()) SettingsBackupManager.discardHeldBack()

        if (ok) {
            SettingsBackupManager.applyRestoredLive(context)
            SettingsBackupManager.requestAutoBackup(context)
        }

        val after = ShizukuSettings.getPreferences()?.all.orEmpty()
        return SettingsWriteOutcome(ok = ok, heldBackKeys = heldKeys, after = after)
    }
}
