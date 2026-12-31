package af.shizuku.fork.agent.core.scripts

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class ScriptMetaEnvelope(
    val version: Int = CURRENT_VERSION,
    val state: ScriptMetaState = ScriptMetaState(),
) {
    companion object {
        const val CURRENT_VERSION = 1
    }
}

object AgentScriptMetaCodec {
    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            prettyPrint = true
        }

    fun encode(state: ScriptMetaState): String =
        json.encodeToString(ScriptMetaEnvelope.serializer(), ScriptMetaEnvelope(state = state))

    fun decode(raw: String): ScriptMetaState {
        if (raw.isBlank()) return ScriptMetaState()
        val envelope = json.decodeFromString(ScriptMetaEnvelope.serializer(), raw)
        require(envelope.version >= 1) { "Unsupported script metadata version ${envelope.version}" }
        return envelope.state
    }
}
