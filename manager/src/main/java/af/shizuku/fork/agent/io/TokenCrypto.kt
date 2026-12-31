package af.shizuku.fork.agent.io

import af.shizuku.manager.utils.sensitivePlainText
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID

object TokenCrypto {
    private const val TOKEN_BYTES = 32
    private const val TOKEN_PREFIX = "szka_"
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
    private val random = SecureRandom()

    fun generateId(): String = UUID.randomUUID().toString()

    fun generateRawToken(): String {
        val bytes = ByteArray(TOKEN_BYTES)
        random.nextBytes(bytes)
        val sb = StringBuilder(TOKEN_PREFIX.length + bytes.size)
        sb.append(TOKEN_PREFIX)
        for (b in bytes) {
            sb.append(ALPHABET[(b.toInt() and 0xFF) % ALPHABET.length])
        }
        return sb.toString()
    }

    fun sha256Hex(raw: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        val out = CharArray(digest.size * 2)
        val hex = "0123456789abcdef"
        for (i in digest.indices) {
            val v = digest[i].toInt() and 0xFF
            out[i * 2] = hex[v ushr 4]
            out[i * 2 + 1] = hex[v and 0x0F]
        }
        return String(out)
    }

    fun copyToClipboard(
        context: Context,
        text: String,
        sensitive: Boolean,
    ): Boolean =
        runCatching {
            val clip =
                if (sensitive) {
                    sensitivePlainText("Shizuku+", text)
                } else {
                    ClipData.newPlainText("Shizuku+", text)
                }
            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
        }.isSuccess
}
