package af.shizuku.fork.agent.core.tokens

object AgentTokenPolicy {
    const val MAX_NAME_LENGTH = 80
    private val HEX_SHA256 = Regex("^[0-9a-f]{64}$")

    fun normalizeTokenCandidate(raw: String?): String? {
        val cleaned =
            raw
                ?.trim()
                ?.removeSurrounding("\"")
                ?.let { if (it.startsWith("auth:")) it.substring(5).trim() else it }
        return cleaned?.takeIf { it.isNotEmpty() }
    }

    fun constantTimeEquals(
        a: String,
        b: String,
    ): Boolean {
        val aBytes = a.toByteArray(Charsets.UTF_8)
        val bBytes = b.toByteArray(Charsets.UTF_8)
        var diff = aBytes.size xor bBytes.size
        val len = minOf(aBytes.size, bBytes.size)
        for (i in 0 until len) {
            diff = diff or (aBytes[i].toInt() xor bBytes[i].toInt())
        }
        return diff == 0
    }

    fun normalizeName(name: String): String {
        val trimmed = name.trim()
        require(trimmed.isNotEmpty()) { "Token name must not be blank" }
        require(trimmed.length <= MAX_NAME_LENGTH) { "Token name must be at most $MAX_NAME_LENGTH characters" }
        return trimmed
    }

    fun createToken(
        existing: List<AgentTokenRecord>,
        id: String,
        name: String,
        tokenHash: String,
        permissions: AgentPermissions,
        nowMs: Long,
    ): List<AgentTokenRecord> {
        val cleanId = id.trim()
        val cleanName = normalizeName(name)
        val cleanHash = tokenHash.trim().lowercase()
        require(cleanId.isNotEmpty()) { "Token id must not be blank" }
        require(HEX_SHA256.matches(cleanHash)) { "Token hash must be 64 lowercase hex characters" }
        require(existing.none { it.id == cleanId }) { "Duplicate token id '$cleanId'" }
        require(existing.none { constantTimeEquals(it.tokenHash, cleanHash) }) { "Duplicate token hash" }

        val record =
            AgentTokenRecord(
                id = cleanId,
                name = cleanName,
                tokenHash = cleanHash,
                permissions = permissions,
                createdAtMs = nowMs,
            )
        return existing + record
    }

    fun updatePermissions(
        existing: List<AgentTokenRecord>,
        id: String,
        permissions: AgentPermissions,
    ): List<AgentTokenRecord> {
        val target = existing.firstOrNull { it.id == id }
        requireNotNull(target) { "Unknown token id '$id'" }
        require(target.isActive) { "Cannot edit revoked token '$id'" }
        return existing.map { if (it.id == id) it.copy(permissions = permissions) else it }
    }

    fun renameToken(
        existing: List<AgentTokenRecord>,
        id: String,
        newName: String,
    ): List<AgentTokenRecord> {
        val cleanName = normalizeName(newName)
        val target = existing.firstOrNull { it.id == id }
        requireNotNull(target) { "Unknown token id '$id'" }
        require(target.isActive) { "Cannot rename revoked token '$id'" }
        return existing.map { if (it.id == id) it.copy(name = cleanName) else it }
    }

    fun revokeToken(
        existing: List<AgentTokenRecord>,
        id: String,
        nowMs: Long,
    ): List<AgentTokenRecord> {
        require(existing.any { it.id == id }) { "Unknown token id '$id'" }
        return existing.map {
            if (it.id == id && it.isActive) it.copy(revokedAtMs = nowMs) else it
        }
    }

    fun touchLastUsed(
        existing: List<AgentTokenRecord>,
        id: String,
        nowMs: Long,
    ): List<AgentTokenRecord> =
        existing.map {
            if (it.id == id && it.isActive) it.copy(lastUsedAtMs = nowMs) else it
        }

    fun authorize(
        tokens: List<AgentTokenRecord>,
        candidateHash: String?,
        capability: AgentCapability,
    ): AuthDecision {
        val cleanHash = candidateHash?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
            ?: return AuthDecision.Denied(AuthDenialReason.MISSING_TOKEN)

        var matched: AgentTokenRecord? = null
        for (record in tokens) {
            if (constantTimeEquals(record.tokenHash, cleanHash)) {
                matched = record
            }
        }
        val token = matched ?: return AuthDecision.Denied(AuthDenialReason.INVALID_TOKEN)
        if (!token.isActive) return AuthDecision.Denied(AuthDenialReason.REVOKED_TOKEN)

        val denial =
            when (capability) {
                AgentCapability.SETTINGS_LIST,
                AgentCapability.SETTINGS_GET,
                -> if (token.permissions.settings.canRead) null else AuthDenialReason.SETTINGS_DISABLED

                AgentCapability.SETTINGS_SET ->
                    when {
                        !token.permissions.settings.canRead -> AuthDenialReason.SETTINGS_DISABLED
                        !token.permissions.settings.canWrite -> AuthDenialReason.SETTINGS_READ_ONLY
                        else -> null
                    }

                AgentCapability.SCRIPTS_LIST,
                AgentCapability.SCRIPTS_GET,
                AgentCapability.SCRIPTS_SAVE,
                AgentCapability.SCRIPTS_DISABLE,
                AgentCapability.SCRIPTS_DELETE,
                -> if (token.permissions.scripts.canAccess) null else AuthDenialReason.SCRIPTS_DISABLED
            }

        return if (denial != null) {
            AuthDecision.Denied(denial)
        } else {
            AuthDecision.Allowed(token)
        }
    }
}
