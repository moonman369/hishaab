package `in`.moonman.hishaab.sync.core

/**
 * Where the next run starts reading the inbox (R-M020-3, R-M020-4).
 *
 * - First run (nothing known) or a filter-rules version change → the whole backfill window, so
 *   messages newly allowed by the rules are not missed (R-M021-4).
 * - Otherwise → the newest known point (server cursor or the phone's own `scannedThroughMs`) minus a
 *   48 h overlap, because a late SMS can carry an older date (BACKEND-FOR-ANDROID §6). Re-reading is
 *   safe: the server answers repeats as duplicates.
 * - Never later than now; never earlier than now − backfillDays except on the first run.
 */
object ReadWindow {
    const val OVERLAP_MS: Long = 48L * 3_600_000L
    private const val DAY_MS: Long = 86_400_000L

    fun start(
        nowMs: Long,
        serverCursorMs: Long?,
        scannedThroughMs: Long?,
        backfillDays: Int,
        rulesChangedSinceLastRun: Boolean,
    ): Long {
        require(backfillDays >= 0) { "backfillDays must be >= 0" }
        val backfillStart = nowMs - backfillDays * DAY_MS
        val firstRun = serverCursorMs == null && scannedThroughMs == null
        if (firstRun || rulesChangedSinceLastRun) return backfillStart
        val newestKnown = maxOf(serverCursorMs ?: 0L, scannedThroughMs ?: 0L)
        return (newestKnown - OVERLAP_MS).coerceIn(backfillStart, nowMs)
    }
}
