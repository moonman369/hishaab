package `in`.moonman.hishaab.sync.core

/** A message you chose to upload although the filter dropped it (Q-M6). Kept on the phone, last 50. */
data class ForcedUploadRecord(val id: String, val sender: String, val receivedAtMs: Long, val reason: DropReason, val atMs: Long)

/**
 * "Upload this one anyway" (Q-M6, answered yes 2026-12-02). One message, on your explicit confirmation in the
 * dropped list, with a "this is stored forever" warning in the UI. It is not a toggle: the filter itself is
 * unchanged and the next run drops the message again (R-M021-8).
 *
 * Safety (H-10): only for a message evaluated in a fully successful run (phase IDLE and date ≤
 * scannedThroughMs). The server cursor then cannot move past any message the phone has not uploaded.
 */
object ForcedUpload {
    const val MAX_RECORDS: Int = 50

    sealed interface Result {
        data class Uploaded(val duplicate: Boolean) : Result
        data class Failed(val code: String) : Result
    }

    /** Drops the server would reject anyway: forcing them only produces a rejection. */
    private val NEVER = setOf(DropReason.INVALID, DropReason.NOT_ON_SERVER_ALLOWLIST)

    /** null = allowed; else why not. */
    fun blocker(reason: DropReason, receivedAtMs: Long, state: SyncState): String? = when {
        reason in NEVER -> "SERVER_WOULD_REJECT"
        state.phase != SyncPhase.IDLE -> "SYNC_NOT_IDLE"
        state.scannedThroughMs == null || receivedAtMs > state.scannedThroughMs -> "NOT_YET_SYNCED"
        else -> null
    }

    /**
     * @param inbox messages read from the inbox (the window the dropped list was built from).
     * @param api null when the phone is not configured.
     */
    fun upload(
        id: String,
        inbox: List<InboxSms>,
        rules: FilterRules,
        api: DeviceApi?,
        store: SyncStateStore,
        lock: RunLock,
        clock: () -> Long,
    ): Result {
        if (api == null) return Result.Failed("NOT_CONFIGURED")
        if (!lock.tryAcquire()) return Result.Failed("SYNC_RUNNING")
        try {
            val state = store.load()
            val msg = inbox.firstOrNull { it.id == id } ?: return Result.Failed("NOT_FOUND")
            val decision = UploadFilter(rules, state.tickedSenders, listOf(UploadFilter.SERVER_ALLOW_ALL)).decide(msg)
            val reason = decision.reason
            if (decision.decision != Decision.DROP || reason == null) return Result.Failed("NOT_DROPPED")
            blocker(reason, msg.receivedAtMs, state)?.let { return Result.Failed(it) }

            return when (val r = api.ingest(listOf(msg))) {
                is ApiResult.Ok -> {
                    r.value.rejected.firstOrNull { it.id == id }?.let { return Result.Failed(it.reason) }
                    val duplicate = id in r.value.duplicate
                    val record = ForcedUploadRecord(msg.id, msg.sender, msg.receivedAtMs, reason, clock())
                    val latest = store.load()
                    store.save(latest.copy(forcedUploads = (latest.forcedUploads + record).takeLast(MAX_RECORDS)))
                    Result.Uploaded(duplicate)
                }
                ApiResult.Unauthorized -> Result.Failed("DEVICE_REVOKED")
                is ApiResult.Retryable -> Result.Failed(r.code)
                is ApiResult.Failed -> Result.Failed(r.code)
            }
        } finally {
            lock.release()
        }
    }
}
