package af.shizuku.fork.agent.io

import af.shizuku.fork.agent.core.scripts.AgentScriptMetaCodec
import af.shizuku.fork.agent.core.scripts.ScriptMetaState
import af.shizuku.fork.agent.core.scripts.ScriptRecord
import af.shizuku.manager.database.ScriptSnippetManager
import af.shizuku.manager.database.ScriptSnippetRoom
import android.content.Context
import kotlinx.coroutines.flow.first
import timber.log.Timber
import java.io.File

interface ScriptsBackend {
    suspend fun getAll(): List<ScriptRecord>

    suspend fun save(
        id: Long?,
        title: String,
        script: String,
        autoRun: Boolean,
    ): Long

    suspend fun delete(record: ScriptRecord)
}

class RoomScriptsBackend(
    private val context: Context,
) : ScriptsBackend {
    private fun ensureInitialized() {
        ScriptSnippetManager.initialize(context.applicationContext)
    }

    override suspend fun getAll(): List<ScriptRecord> {
        ensureInitialized()
        return ScriptSnippetManager.getAll().first().map { it.toRecord() }
    }

    override suspend fun save(
        id: Long?,
        title: String,
        script: String,
        autoRun: Boolean,
    ): Long {
        ensureInitialized()
        return ScriptSnippetManager.save(id, title, script, autoRun)
    }

    override suspend fun delete(record: ScriptRecord) {
        ensureInitialized()
        ScriptSnippetManager.delete(record.toRoom())
    }

    private fun ScriptSnippetRoom.toRecord() =
        ScriptRecord(
            id = id,
            title = title,
            script = script,
            autoRun = autoRun,
            createdAtMs = createdAt,
            updatedAtMs = updatedAt,
        )

    private fun ScriptRecord.toRoom() =
        ScriptSnippetRoom(
            id = id,
            title = title,
            script = script,
            autoRun = autoRun,
            createdAt = createdAtMs,
            updatedAt = updatedAtMs,
        )
}

class ScriptsAdapter(
    private val backend: ScriptsBackend,
    private val metaFile: File,
) {
    private val lock = Any()

    suspend fun getAllScripts(): List<ScriptRecord> = backend.getAll()

    suspend fun saveScript(
        id: Long?,
        title: String,
        script: String,
        autoRun: Boolean,
    ): Long = backend.save(id, title, script, autoRun)

    suspend fun deleteScript(record: ScriptRecord) = backend.delete(record)

    fun loadMeta(): ScriptMetaState =
        synchronized(lock) {
            if (!metaFile.exists()) return ScriptMetaState()
            return try {
                AgentScriptMetaCodec.decode(metaFile.readText(Charsets.UTF_8))
            } catch (e: Exception) {
                Timber.tag(TAG).e(e, "Failed to read agent script metadata")
                ScriptMetaState()
            }
        }

    fun updateMeta(transform: (ScriptMetaState) -> ScriptMetaState): ScriptMetaState =
        synchronized(lock) {
            val current =
                if (!metaFile.exists()) {
                    ScriptMetaState()
                } else {
                    runCatching { AgentScriptMetaCodec.decode(metaFile.readText(Charsets.UTF_8)) }
                        .getOrDefault(ScriptMetaState())
                }
            val next = transform(current)
            TokenStore.writeAtomically(metaFile, AgentScriptMetaCodec.encode(next))
            next
        }

    companion object {
        private const val TAG = "ForkScriptsAdapter"
        private const val META_FILE_NAME = "fork_agent_scripts_meta.json"

        fun defaultMetaFile(context: Context): File = File(context.applicationContext.filesDir, META_FILE_NAME)
    }
}
