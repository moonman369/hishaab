package `in`.moonman.hishaab.sync.core

/**
 * The plain, JSON-able objects the Expo bridge returns (SPEC §2.4, §4.7). Pure, so their shape is tested on
 * the JVM; the TS types in modules/hishaab-sync/src/index.ts mirror them. Never contains a body or a token.
 */
object BridgeMaps {
    fun status(s: SyncState, filterVersion: Int): Map<String, Any?> = mapOf(
        "state" to s.phase.name,
        "lastRunAtMs" to s.lastRunAtMs,
        "lastSuccessAtMs" to s.lastSuccessAtMs,
        "nextRunAtMs" to s.nextRunAtMs,
        "lastError" to s.lastError?.let { mapOf("code" to it.code, "at" to it.atMs) },
        "lastRun" to s.lastRun?.let(::counts),
        "filterVersion" to filterVersion,
    )

    fun counts(c: RunCounts): Map<String, Any?> = mapOf(
        "read" to c.read,
        "dropped" to c.dropped.entries.sortedBy { it.key }.associate { it.key.name to it.value },
        "uploaded" to c.uploaded,
        "accepted" to c.accepted,
        "duplicate" to c.duplicate,
        "rejected" to c.rejected,
        "batches" to c.batches,
        "batchesDone" to c.batchesDone,
    )

    fun rejected(r: RejectedItem): Map<String, Any?> =
        mapOf("id" to r.id, "sender" to r.sender, "receivedAtMs" to r.receivedAtMs, "reason" to r.reason)

    fun sender(s: SenderSummary): Map<String, Any?> = mapOf(
        "middlePart" to s.middlePart, "rawSenders" to s.rawSenders, "count" to s.count,
        "lastAtMs" to s.lastAtMs, "sample" to s.sample, "suggested" to s.suggested,
    )

    fun item(i: LocalItem): Map<String, Any?> =
        mapOf("id" to i.id, "sender" to i.sender, "receivedAtMs" to i.receivedAtMs, "sample" to i.sample)

    fun preview(p: UploadPreview): Map<String, Any?> = mapOf(
        "uploadCount" to p.uploadCount,
        "dropped" to p.dropped.entries.sortedBy { it.key }.associate { it.key.name to it.value },
        "uploads" to p.uploads.map(::item),
    )

    fun dropped(d: DroppedItem): Map<String, Any?> = mapOf(
        "id" to d.id, "sender" to d.sender, "receivedAtMs" to d.receivedAtMs, "reason" to d.reason.name,
        "rule" to d.rule, "sample" to d.sample, "uploadAnywayBlocker" to d.uploadAnywayBlocker,
    )

    fun forced(f: ForcedUploadRecord): Map<String, Any?> = mapOf(
        "id" to f.id, "sender" to f.sender, "receivedAtMs" to f.receivedAtMs, "reason" to f.reason.name, "atMs" to f.atMs,
    )
}
