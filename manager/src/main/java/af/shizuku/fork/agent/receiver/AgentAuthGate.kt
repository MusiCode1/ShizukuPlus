package af.shizuku.fork.agent.receiver

import af.shizuku.fork.agent.core.tokens.AgentCapability
import af.shizuku.fork.agent.core.tokens.AgentTokenPolicy
import af.shizuku.fork.agent.core.tokens.AuthDecision
import af.shizuku.fork.agent.io.TokenCrypto
import af.shizuku.fork.agent.io.TokenStore
import android.content.Intent

/**
 * Single shared authentication and authorization gate for all fork agent BroadcastReceivers.
 * Evaluates per-agent SHA-256 hashed tokens and records last-used timestamps on allowed requests.
 */
class AgentAuthGate(
    private val store: TokenStore,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    fun evaluate(
        intent: Intent,
        capability: AgentCapability,
    ): AuthDecision {
        val raw =
            intent.getStringExtra("auth")
                ?: intent.getStringExtra("token")
                ?: intent.getStringExtra("auth_token")
        val normalized = AgentTokenPolicy.normalizeTokenCandidate(raw)
        val candidateHash = normalized?.let(TokenCrypto::sha256Hex)

        val decision = AgentTokenPolicy.authorize(store.load(), candidateHash, capability)
        if (decision is AuthDecision.Allowed) {
            val now = clockMs()
            runCatching {
                store.update { current ->
                    AgentTokenPolicy.touchLastUsed(current, decision.token.id, now)
                }
            }
        }
        return decision
    }
}
