package `in`.moonman.hishaab.sync.core

/**
 * Cuts the messages to upload into ordered batches (R-M020-5, H-10): oldest first, ties by id, so a
 * run that stops at a failed batch never leaves a gap behind what the server has confirmed.
 */
object BatchPlanner {
    /** The server's limit per `POST /ingest/sms`. */
    const val SERVER_MAX: Int = 500
    const val DEFAULT_SIZE: Int = 100

    private val ORDER = compareBy<InboxSms>({ it.receivedAtMs }, { it.id })

    fun batches(msgs: List<InboxSms>, size: Int = DEFAULT_SIZE): List<List<InboxSms>> {
        require(size in 1..SERVER_MAX) { "batch size must be 1..$SERVER_MAX" }
        return msgs.sortedWith(ORDER).chunked(size)
    }
}
