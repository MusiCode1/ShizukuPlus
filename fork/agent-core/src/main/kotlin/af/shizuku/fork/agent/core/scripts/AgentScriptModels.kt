package af.shizuku.fork.agent.core.scripts

import kotlinx.serialization.Serializable

@Serializable
data class ScriptRecord(
    val id: Long,
    val title: String,
    val script: String,
    val autoRun: Boolean,
    val createdAtMs: Long,
    val updatedAtMs: Long,
)

@Serializable
data class ScriptAttribution(
    val scriptId: Long,
    val createdByTokenId: String? = null,
    val createdByTokenName: String? = null,
    val lastEditedByTokenId: String,
    val lastEditedByTokenName: String,
    val lastEditedAtMs: Long,
)

@Serializable
data class ScriptBackupEntry(
    val scriptId: Long,
    val title: String,
    val script: String,
    val autoRun: Boolean,
    val backedUpAtMs: Long,
    val reason: String,
    val tokenId: String,
    val tokenName: String,
)

@Serializable
data class ScriptMetaState(
    val attributions: List<ScriptAttribution> = emptyList(),
    val backups: List<ScriptBackupEntry> = emptyList(),
)
