package `in`.moonman.hishaab.sync.worker

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import `in`.moonman.hishaab.sync.core.NextRun
import java.util.concurrent.TimeUnit

/**
 * WorkManager scheduling (R-M022-1..4).
 *
 * - The daily run is a **one-time** request named [DAILY] with an initial delay to the next fire time and a
 *   network constraint, re-enqueued at the end of every run. WorkManager keeps it across reboots (AC-M022-10)
 *   and runs it once the network is back (AC-M022-8).
 * - "Sync now" is a separate unique request [NOW] with KEEP, so two taps start one run (AC-M022-9). The
 *   in-process [SyncGraph.lock] stops it overlapping a daily run that is already going.
 *
 * Why two names (decision 2026-11-28): a run that re-enqueues itself under its own name with KEEP is ignored
 * (it is still running), so the end-of-run reschedule uses REPLACE, which must not cancel a pending Sync now.
 */
object Scheduler {
    const val DAILY = "hishaab-sync"
    const val NOW = "hishaab-sync-now"
    private const val BACKOFF_SECONDS = 30L

    private val network = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    /** Replaces the pending daily run with one at [atMs]. */
    fun scheduleDaily(context: Context, atMs: Long, policy: ExistingWorkPolicy = ExistingWorkPolicy.REPLACE) {
        val delay = (atMs - System.currentTimeMillis()).coerceAtLeast(0)
        val request = OneTimeWorkRequestBuilder<SyncWorker>()
            .setInitialDelay(delay, TimeUnit.MILLISECONDS)
            .setConstraints(network)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_SECONDS, TimeUnit.SECONDS)
            .addTag(DAILY)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(DAILY, policy, request)
    }

    /**
     * Makes sure a daily run is pending (app start, after setup). Keeps an existing one. A missed run
     * (time in the past) starts as soon as the network allows, then catches up on everything since.
     */
    fun ensureScheduled(context: Context): Long {
        val s = SyncGraph.store(context).load()
        val now = System.currentTimeMillis()
        val at = s.nextRunAtMs
            ?: NextRun.afterOrFallback(now, s.scanCron ?: NextRun.FALLBACK_CRON, s.scanZone ?: NextRun.FALLBACK_ZONE).atMs
        scheduleDaily(context, at, ExistingWorkPolicy.KEEP)
        return at
    }

    /** "Sync now": expedited, falling back to normal work when out of quota (R-M022-4). */
    fun syncNow(context: Context) {
        val request = OneTimeWorkRequestBuilder<SyncWorker>()
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .setConstraints(network)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_SECONDS, TimeUnit.SECONDS)
            .addTag(NOW)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(NOW, ExistingWorkPolicy.KEEP, request)
    }
}
