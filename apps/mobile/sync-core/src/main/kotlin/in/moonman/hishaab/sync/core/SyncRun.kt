package `in`.moonman.hishaab.sync.core

import java.util.concurrent.atomic.AtomicBoolean

/** Reads `content://sms/inbox` from [sinceMs] (inclusive), oldest first, values untouched (H-9). */
fun interface Inbox {
    /** @throws InboxUnavailableException when the inbox cannot be read (permission revoked). */
    fun read(sinceMs: Long): List<InboxSms>
}

class InboxUnavailableException(message: String) : Exception(message)

/** Persists [SyncState]; the Android store also emits the new status to JS on every save (R-M022-9). */
interface SyncStateStore {
    fun load(): SyncState
    fun save(state: SyncState)
}

/** INFO-level log lines: counts, ids, error codes only (H-3, R-M022-7). */
fun interface SyncLog {
    fun info(message: String)

    companion object {
        val NONE = SyncLog { }
    }
}

/** In-process "one run at a time" (R-M022-1, together with WorkManager's unique work). */
class RunLock {
    private val held = AtomicBoolean(false)
    fun tryAcquire(): Boolean = held.compareAndSet(false, true)
    fun release() = held.set(false)
}

enum class RunOutcome {
    /** Finished (IDLE, FAILED or NEEDS_SETUP): schedule the next daily run. */
    DONE,

    /** Transient failure: let WorkManager retry with backoff (RETRYING). */
    RETRY,

    /** Another run holds the lock: exit quietly. */
    SKIPPED,
}

data class RunResult(val outcome: RunOutcome, val nextRunAtMs: Long, val state: SyncState)

/**
 * One sync run, step by step (SPEC-M022 "A run, step by step"). Plain Kotlin behind small interfaces, so the
 * whole run is tested on the JVM. The Android worker supplies the inbox, the API, the store and the schedule.
 */
class SyncRun(
    private val inbox: Inbox,
    private val store: SyncStateStore,
    private val rules: FilterRules,
    private val lock: RunLock,
    private val clock: () -> Long,
    private val log: SyncLog = SyncLog.NONE,
    private val batchSize: Int = BatchPlanner.DEFAULT_SIZE,
    private val maxAttempts: Int = MAX_ATTEMPTS,
) {
    /**
     * @param api null when the phone is not configured (no device token yet).
     * @param smsPermission whether READ_SMS is granted right now.
     * @param attempt WorkManager's run attempt count (0 for the first try).
     * @param onDeviceRevoked clears the device token and id (`clearDevice()`), after a 401.
     */
    fun run(api: DeviceApi?, smsPermission: Boolean, attempt: Int, onDeviceRevoked: () -> Unit): RunResult {
        // 1. One run at a time.
        if (!lock.tryAcquire()) {
            val s = store.load()
            return RunResult(RunOutcome.SKIPPED, s.nextRunAtMs ?: nextRun(s, clock()), s)
        }
        try {
            return runLocked(api, smsPermission, attempt, onDeviceRevoked)
        } finally {
            lock.release()
        }
    }

    private fun runLocked(api: DeviceApi?, smsPermission: Boolean, attempt: Int, onDeviceRevoked: () -> Unit): RunResult {
        val now = clock()
        var s = store.load().copy(phase = SyncPhase.RUNNING, lastRunAtMs = now)
        store.save(s)
        log.info("event=sync_run_start attempt=$attempt")

        // 2. Configured and allowed to read SMS?
        if (api == null) return needsSetup(s, now, "NOT_CONFIGURED")
        if (!smsPermission) return needsSetup(s, now, "SMS_PERMISSION_MISSING")
        // R-M030-1: no ticked sender = setup not finished. Stop before reading, so the window does not move
        // and the backfill after setup still reads the whole month (decision 2026-12-02).
        if (s.tickedSenders.isEmpty()) return needsSetup(s, now, "NO_SENDERS_TICKED")

        // 3. Server config.
        val config = when (val r = api.config()) {
            is ApiResult.Ok -> r.value
            ApiResult.Unauthorized -> return revoked(s, now, onDeviceRevoked)
            is ApiResult.Retryable -> return retry(s, now, r.code, attempt)
            is ApiResult.Failed -> return failed(s, now, r.code)
        }
        s = s.copy(scanCron = config.scanCron, scanZone = config.scanZone)

        // 4. Read window and inbox.
        val windowStart = ReadWindow.start(
            nowMs = now,
            serverCursorMs = config.cursorMs,
            scannedThroughMs = s.scannedThroughMs,
            backfillDays = config.backfillDays,
            // A rules change or a newly ticked sender can allow older messages: re-read the backfill window once.
            rulesChangedSinceLastRun = s.rulesVersionAtLastSuccess != rules.version || sendersAdded(s),
        )
        val messages = try {
            inbox.read(windowStart)
        } catch (e: InboxUnavailableException) {
            return needsSetup(s, now, "SMS_PERMISSION_MISSING")
        }

        // 5. Filter.
        val filter = UploadFilter(rules, s.tickedSenders, config.senderAllowlist)
        val dropped = mutableMapOf<DropReason, Int>()
        val uploads = ArrayList<InboxSms>()
        for (m in messages) {
            val d = filter.decide(m)
            if (d.decision == Decision.UPLOAD) uploads += m else d.reason?.let { dropped.merge(it, 1, Int::plus) }
        }

        // 6. Upload, oldest first; stop at the first failed batch (H-10).
        val batches = BatchPlanner.batches(uploads, batchSize)
        var counts = RunCounts(read = messages.size, dropped = dropped, uploaded = 0, batches = batches.size)
        val byId = uploads.associateBy { it.id }
        var rejected = s.rejected
        for ((index, batch) in batches.withIndex()) {
            when (val r = api.ingest(batch)) {
                is ApiResult.Ok -> {
                    val result = r.value
                    counts = counts.copy(
                        uploaded = counts.uploaded + batch.size,
                        accepted = counts.accepted + result.accepted.size,
                        duplicate = counts.duplicate + result.duplicate.size,
                        rejected = counts.rejected + result.rejected.size,
                    )
                    // R-M022-6: keep id, sender, date and reason; never the body; never re-sent automatically.
                    rejected = (rejected + result.rejected.map { rej ->
                        val m = byId[rej.id]
                        RejectedItem(rej.id, m?.sender ?: "", m?.receivedAtMs ?: 0L, rej.reason)
                    }).takeLast(SyncState.MAX_REJECTED)
                    counts = counts.copy(batchesDone = index + 1)
                    s = s.copy(rejected = rejected, lastRun = counts)
                    // HASH_MISMATCH means an id bug on the phone: loud, stop the run (SPEC §4.6).
                    if (result.rejected.any { it.reason == "HASH_MISMATCH" }) return failed(s, now, "HASH_MISMATCH")
                    store.save(s) // progress (still RUNNING); the window only moves at the end
                }
                ApiResult.Unauthorized -> return revoked(s.copy(lastRun = counts), now, onDeviceRevoked)
                is ApiResult.Retryable -> {
                    log.info("event=sync_batch_failed batch=${index + 1}/${batches.size} code=${r.code}")
                    return retry(s.copy(lastRun = counts), now, r.code, attempt)
                }
                is ApiResult.Failed -> return failed(s.copy(lastRun = counts), now, r.code)
            }
        }

        // 7. Every batch succeeded: the window may move forward (R-M020-4, R-M022-5).
        val newestEvaluated = messages.maxOfOrNull { it.receivedAtMs }
        val scannedThrough = listOfNotNull(s.scannedThroughMs, newestEvaluated).maxOrNull()
        s = s.copy(
            phase = SyncPhase.IDLE,
            lastSuccessAtMs = now,
            lastError = null,
            lastRun = counts,
            scannedThroughMs = scannedThrough,
            rulesVersionAtLastSuccess = rules.version,
            tickedAtLastSuccess = s.tickedSenders,
        )
        return done(s, now)
    }

    private fun sendersAdded(s: SyncState): Boolean =
        s.tickedAtLastSuccess?.containsAll(s.tickedSenders) != true

    private fun needsSetup(s: SyncState, now: Long, code: String): RunResult =
        done(s.copy(phase = SyncPhase.NEEDS_SETUP, lastError = SyncError(code, now)), now)

    private fun revoked(s: SyncState, now: Long, onDeviceRevoked: () -> Unit): RunResult {
        onDeviceRevoked()
        return done(s.copy(phase = SyncPhase.NEEDS_SETUP, lastError = SyncError("DEVICE_REVOKED", now)), now)
    }

    private fun failed(s: SyncState, now: Long, code: String): RunResult =
        done(s.copy(phase = SyncPhase.FAILED, lastError = SyncError(code, now)), now)

    /** R-M022-3: backoff is WorkManager's; after [maxAttempts] tries the run is FAILED and the next daily run starts fresh. */
    private fun retry(s: SyncState, now: Long, code: String, attempt: Int): RunResult {
        if (attempt + 1 >= maxAttempts) return failed(s, now, code)
        val next = s.copy(phase = SyncPhase.RETRYING, lastError = SyncError(code, now))
        store.save(next)
        logEnd(next)
        return RunResult(RunOutcome.RETRY, nextRun(next, now), next)
    }

    /** 8. Always: the next daily run. An unusable server schedule falls back to 22:00 IST and is reported. */
    private fun done(s: SyncState, now: Long): RunResult {
        val planned = NextRun.afterOrFallback(now, s.scanCron ?: NextRun.FALLBACK_CRON, s.scanZone ?: NextRun.FALLBACK_ZONE)
        val withSchedule = s.copy(
            nextRunAtMs = planned.atMs,
            lastError = if (planned.errorCode != null && s.lastError == null) SyncError(planned.errorCode, now) else s.lastError,
        )
        store.save(withSchedule)
        logEnd(withSchedule)
        return RunResult(RunOutcome.DONE, planned.atMs, withSchedule)
    }

    private fun nextRun(s: SyncState, now: Long): Long =
        NextRun.afterOrFallback(now, s.scanCron ?: NextRun.FALLBACK_CRON, s.scanZone ?: NextRun.FALLBACK_ZONE).atMs

    private fun logEnd(s: SyncState) {
        val c = s.lastRun
        val dropped = c?.dropped?.toSortedMap()?.entries?.joinToString(",") { "${it.key}:${it.value}" } ?: ""
        log.info(
            "event=sync_run_end state=${s.phase} code=${s.lastError?.code ?: "-"} read=${c?.read ?: 0} uploaded=${c?.uploaded ?: 0} " +
                "accepted=${c?.accepted ?: 0} duplicate=${c?.duplicate ?: 0} rejected=${c?.rejected ?: 0} batches=${c?.batches ?: 0} dropped=$dropped",
        )
    }

    companion object {
        const val MAX_ATTEMPTS: Int = 5
    }
}
