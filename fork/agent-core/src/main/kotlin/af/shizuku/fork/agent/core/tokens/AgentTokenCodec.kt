package af.shizuku.fork.agent.core.tokens

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class TokenStoreEnvelope(
    val version: Int = CURRENT_VERSION,
    val tokens: List<AgentTokenRecord> = emptyList(),
) {
    companion object {
        const val CURRENT_VERSION = 1
    }
}

object AgentTokenCodec {
    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            prettyPrint = true
        }

    fun encode(tokens: List<AgentTokenRecord>): String =
        json.encodeToString(
            TokenStoreEnvelope.serializer(),
            TokenStoreEnvelope(version = TokenStoreEnvelope.CURRENT_VERSION, tokens = tokens),
        )

    fun decode(raw: String): List<AgentTokenRecord> {
        if (raw.isBlank()) return emptyList()
        val envelope = json.decodeFromString(TokenStoreEnvelope.serializer(), raw)
        require(envelope.version >= 1) { "Unsupported token store version ${envelope.version}" }
        return envelope.tokens
    }
}
