package `in`.moonman.hishaab.sync.core

import java.security.MessageDigest

/**
 * The message id shared with the backend (SPEC §4.1, R-M020-1):
 * `lowercase_hex(SHA-256(UTF8(sender + "\n" + body + "\n" + receivedAtMs)))`.
 *
 * H-9: the inputs are the inbox values **untouched**: no trim, no case change, no newline change.
 */
object SmsId {
    private val HEX = "0123456789abcdef".toCharArray()

    fun of(sender: String, body: String, receivedAtMs: Long): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$sender\n$body\n$receivedAtMs".toByteArray(Charsets.UTF_8))
        val out = CharArray(digest.size * 2)
        digest.forEachIndexed { i, b ->
            val v = b.toInt() and 0xff
            out[i * 2] = HEX[v ushr 4]
            out[i * 2 + 1] = HEX[v and 0x0f]
        }
        return String(out)
    }
}

/** One inbox row, exactly as read from `content://sms/inbox` (`address`, `body`, `date`). */
data class InboxSms(val sender: String, val body: String, val receivedAtMs: Long) {
    /** The shared id of this message (§4.1). */
    val id: String by lazy { SmsId.of(sender, body, receivedAtMs) }

    /** Never print bodies (H-3). */
    override fun toString(): String = "InboxSms(sender=$sender, receivedAtMs=$receivedAtMs, bodyLength=${body.length})"
}
