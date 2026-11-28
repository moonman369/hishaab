package `in`.moonman.hishaab.sync.inbox

import android.content.Context
import android.net.Uri
import `in`.moonman.hishaab.sync.core.Inbox
import `in`.moonman.hishaab.sync.core.InboxSms
import `in`.moonman.hishaab.sync.core.InboxUnavailableException

/**
 * Reads `content://sms/inbox` (SPEC-M022): columns `address, body, date`, `date >= windowStart`, oldest first.
 * Values are passed on untouched (H-9). Read-only: nothing in the inbox is ever changed (R-M022-8).
 */
class InboxReader(private val context: Context) : Inbox {
    override fun read(sinceMs: Long): List<InboxSms> {
        val cursor = try {
            context.contentResolver.query(INBOX, COLUMNS, "date >= ?", arrayOf(sinceMs.toString()), "date ASC")
        } catch (e: SecurityException) {
            throw InboxUnavailableException("READ_SMS not granted")
        } ?: throw InboxUnavailableException("inbox query returned no cursor")

        val out = ArrayList<InboxSms>(cursor.count.coerceAtLeast(0))
        cursor.use { c ->
            val address = c.getColumnIndexOrThrow("address")
            val body = c.getColumnIndexOrThrow("body")
            val date = c.getColumnIndexOrThrow("date")
            while (c.moveToNext()) {
                // A row without sender, body or date cannot be uploaded (the server would reject it).
                if (c.isNull(address) || c.isNull(body) || c.isNull(date)) continue
                out += InboxSms(sender = c.getString(address), body = c.getString(body), receivedAtMs = c.getLong(date))
            }
        }
        return out
    }

    companion object {
        private val INBOX: Uri = Uri.parse("content://sms/inbox")
        private val COLUMNS = arrayOf("address", "body", "date")
    }
}
