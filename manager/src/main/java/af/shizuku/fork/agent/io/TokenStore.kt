package af.shizuku.fork.agent.io

import af.shizuku.fork.agent.core.tokens.AgentTokenCodec
import af.shizuku.fork.agent.core.tokens.AgentTokenRecord
import android.content.Context
import timber.log.Timber
import java.io.File
import java.io.FileOutputStream

/**
 * Private file-backed token store kept completely outside SharedPreferences so settings backups
 * and sync never export or restore agent tokens. Stores SHA-256 hashes only.
 */
class TokenStore(
    private val file: File,
) {
    private val lock = Any()

    fun load(): List<AgentTokenRecord> =
        synchronized(lock) {
            if (!file.exists()) return emptyList()
            return try {
                AgentTokenCodec.decode(file.readText(Charsets.UTF_8))
            } catch (e: Exception) {
                Timber.tag(TAG).e(e, "Failed to read agent token store")
                emptyList()
            }
        }

    fun save(tokens: List<AgentTokenRecord>) {
        synchronized(lock) {
            writeAtomically(file, AgentTokenCodec.encode(tokens))
        }
    }

    fun update(transform: (List<AgentTokenRecord>) -> List<AgentTokenRecord>): List<AgentTokenRecord> =
        synchronized(lock) {
            val current =
                if (!file.exists()) {
                    emptyList()
                } else {
                    runCatching { AgentTokenCodec.decode(file.readText(Charsets.UTF_8)) }.getOrDefault(emptyList())
                }
            val next = transform(current)
            writeAtomically(file, AgentTokenCodec.encode(next))
            next
        }

    companion object {
        private const val TAG = "ForkTokenStore"
        private const val FILE_NAME = "fork_agent_tokens.json"

        fun defaultFile(context: Context): File = File(context.applicationContext.filesDir, FILE_NAME)

        internal fun writeAtomically(
            target: File,
            content: String,
        ) {
            target.parentFile?.mkdirs()
            val tmp = File(target.parentFile, "${target.name}.tmp")
            FileOutputStream(tmp).use { out ->
                out.write(content.toByteArray(Charsets.UTF_8))
                out.fd.sync()
            }
            restrictPermissions(tmp)
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            restrictPermissions(target)
        }

        private fun restrictPermissions(file: File) {
            file.setReadable(false, false)
            file.setReadable(true, true)
            file.setWritable(false, false)
            file.setWritable(true, true)
        }
    }
}
