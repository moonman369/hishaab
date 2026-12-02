package `in`.moonman.hishaab.sync.core

/**
 * Lists built on the phone for the phone only (R-M021-7, R-M023-3, R-M030-3): they are never uploaded.
 */
object Samples {
    const val MAX_CHARS: Int = 60
    private val WHITESPACE = Regex("\\s+")

    /**
     * R-M023-3: the first 60 characters (whitespace collapsed for display), with every digit after the first
     * two replaced by `•`, so account numbers, codes and amounts are not readable over your shoulder.
     */
    fun mask(body: String): String {
        val flat = WHITESPACE.replace(body, " ").trim()
        val cut = if (flat.codePointCount(0, flat.length) > MAX_CHARS) flat.take(flat.offsetByCodePoints(0, MAX_CHARS)) + "…" else flat
        var digitsShown = 0
        val out = StringBuilder(cut.length)
        for (ch in cut) {
            if (ch in '0'..'9') {
                if (digitsShown < 2) {
                    out.append(ch)
                    digitsShown++
                } else {
                    out.append('•')
                }
            } else {
                out.append(ch)
            }
        }
        return out.toString()
    }
}

/** SPEC §4.7 `SenderSummary`, for the sender picker (SPEC-M030 step 3). */
data class SenderSummary(
    val middlePart: String,
    val rawSenders: List<String>,
    val count: Int,
    val lastAtMs: Long,
    /** Masked sample of the newest message. */
    val sample: String,
    /** Looks like a bank or fund house: suggested to you, never ticked for you. */
    val suggested: Boolean,
)

object SenderSummaries {
    private val SUGGESTED_PREFIXES = listOf("AXIS", "SBI")
    private val SUGGESTED_PARTS = listOf("MF", "AMC", "CAMS", "KFIN")

    fun looksLikeBankOrFundHouse(middlePart: String): Boolean =
        SUGGESTED_PREFIXES.any { middlePart.startsWith(it) } || SUGGESTED_PARTS.any { middlePart.contains(it) }

    /** Header ids only (phone numbers and short codes cannot be ticked); suggested first, then by count, then newest. */
    fun of(msgs: List<InboxSms>): List<SenderSummary> =
        msgs.mapNotNull { m -> SenderIds.middlePart(m.sender)?.let { it to m } }
            .groupBy({ it.first }, { it.second })
            .map { (part, ms) ->
                val newest = ms.maxBy { it.receivedAtMs }
                SenderSummary(
                    middlePart = part,
                    rawSenders = ms.map { it.sender }.distinct().sorted(),
                    count = ms.size,
                    lastAtMs = newest.receivedAtMs,
                    sample = Samples.mask(newest.body),
                    suggested = looksLikeBankOrFundHouse(part),
                )
            }
            .sortedWith(compareByDescending<SenderSummary> { it.suggested }.thenByDescending { it.count }.thenByDescending { it.lastAtMs })
}

/** One message as shown in local lists: no full body, ever. */
data class LocalItem(val id: String, val sender: String, val receivedAtMs: Long, val sample: String)

/** SPEC §4.7 `FilterPreview` (SPEC-M030 step 4): what a run would upload, without uploading. */
data class UploadPreview(val uploadCount: Int, val dropped: Map<DropReason, Int>, val uploads: List<LocalItem>) {
    companion object {
        /** Cap on listed uploads handed to JS; the count is always exact. */
        const val MAX_LISTED: Int = 500

        fun of(filter: UploadFilter, msgs: List<InboxSms>): UploadPreview {
            val uploads = ArrayList<InboxSms>()
            val dropped = mutableMapOf<DropReason, Int>()
            for (m in msgs) {
                val d = filter.decide(m)
                if (d.decision == Decision.UPLOAD) uploads += m else d.reason?.let { dropped.merge(it, 1, Int::plus) }
            }
            val listed = uploads.sortedByDescending { it.receivedAtMs }.take(MAX_LISTED)
                .map { LocalItem(it.id, it.sender, it.receivedAtMs, Samples.mask(it.body)) }
            return UploadPreview(uploads.size, dropped, listed)
        }
    }
}

/** SPEC §4.7 `DroppedItem`, plus whether "Upload this one anyway" (Q-M6) is allowed and why not. */
data class DroppedItem(
    val id: String,
    val sender: String,
    val receivedAtMs: Long,
    val reason: DropReason,
    val rule: String?,
    val sample: String,
    /** null = may be uploaded anyway; else a code (SERVER_WOULD_REJECT, SYNC_NOT_IDLE, NOT_YET_SYNCED). */
    val uploadAnywayBlocker: String?,
)

object DroppedList {
    const val MAX_LISTED: Int = 500

    /** Newest first. */
    fun of(filter: UploadFilter, msgs: List<InboxSms>, state: SyncState): List<DroppedItem> =
        msgs.asSequence()
            .map { it to filter.decide(it) }
            .filter { it.second.decision == Decision.DROP }
            .sortedByDescending { it.first.receivedAtMs }
            .take(MAX_LISTED)
            .map { (m, d) ->
                val reason = requireNotNull(d.reason)
                DroppedItem(m.id, m.sender, m.receivedAtMs, reason, d.rule, Samples.mask(m.body), ForcedUpload.blocker(reason, m.receivedAtMs, state))
            }
            .toList()
}
