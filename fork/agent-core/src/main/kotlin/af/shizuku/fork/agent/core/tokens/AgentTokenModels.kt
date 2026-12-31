package af.shizuku.fork.agent.core.tokens

import kotlinx.serialization.Serializable

@Serializable
enum class SettingsLevel {
    NONE,
    READ,
    NORMAL,
    EXTENDED,
    ;

    val canRead: Boolean
        get() = this != NONE

    val canWrite: Boolean
        get() = this == NORMAL || this == EXTENDED

    val canEnablePrivileged: Boolean
        get() = this == EXTENDED
}

@Serializable
enum class ScriptsAccess {
    OFF,
    FREE,
    ;

    val canAccess: Boolean
        get() = this == FREE
}

@Serializable
data class AgentPermissions(
    val settings: SettingsLevel = SettingsLevel.NONE,
    val scripts: ScriptsAccess = ScriptsAccess.OFF,
) {
    val hasAnyAccess: Boolean
        get() = settings.canRead || scripts.canAccess
}

@Serializable
data class AgentTokenRecord(
    val id: String,
    val name: String,
    val tokenHash: String,
    val permissions: AgentPermissions,
    val createdAtMs: Long,
    val lastUsedAtMs: Long? = null,
    val revokedAtMs: Long? = null,
) {
    val isActive: Boolean
        get() = revokedAtMs == null
}

enum class AgentCapability {
    SETTINGS_LIST,
    SETTINGS_GET,
    SETTINGS_SET,
    SCRIPTS_LIST,
    SCRIPTS_GET,
    SCRIPTS_SAVE,
    SCRIPTS_DISABLE,
    SCRIPTS_DELETE,
}

enum class AuthDenialReason {
    MISSING_TOKEN,
    INVALID_TOKEN,
    REVOKED_TOKEN,
    SETTINGS_DISABLED,
    SETTINGS_READ_ONLY,
    SCRIPTS_DISABLED,
}

sealed class AuthDecision {
    data class Allowed(
        val token: AgentTokenRecord,
    ) : AuthDecision()

    data class Denied(
        val reason: AuthDenialReason,
    ) : AuthDecision()
}
