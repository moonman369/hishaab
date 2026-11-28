package `in`.moonman.hishaab.sync.worker

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import `in`.moonman.hishaab.sync.core.NextRun
import `in`.moonman.hishaab.sync.core.OkHttpDeviceApi
import `in`.moonman.hishaab.sync.core.RunOutcome
import `in`.moonman.hishaab.sync.core.SyncError
import `in`.moonman.hishaab.sync.core.SyncPhase
import `in`.moonman.hishaab.sync.core.SyncRun
import `in`.moonman.hishaab.sync.inbox.InboxReader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The daily run and "Sync now" (SPEC-M022). All decisions are in sync-core's [SyncRun]; this class only wires
 * Android in: the inbox, the Keystore secrets, the permission check and WorkManager's retry/backoff.
 */
class SyncWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val ctx = applicationContext
        val secrets = SyncGraph.secrets(ctx)
        val store = SyncGraph.store(ctx)
        try {
            val token = secrets.deviceToken
            val base = secrets.apiBase
            val api = if (token != null && base != null) OkHttpDeviceApi(base, token, SyncGraph.http) else null
            val smsPermission = ctx.checkSelfPermission(Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED

            val run = SyncRun(InboxReader(ctx), store, SyncGraph.rules(), SyncGraph.lock, System::currentTimeMillis, SyncGraph.log)
            val result = run.run(api, smsPermission, runAttemptCount) { secrets.clearDevice() }
            when (result.outcome) {
                RunOutcome.RETRY -> Result.retry()
                RunOutcome.SKIPPED -> Result.success()
                RunOutcome.DONE -> {
                    // 8. Always schedule the next daily run (R-M022-2). Last action: this may replace (and so
                    // end) this very work when it is the daily one; everything is already saved.
                    Scheduler.scheduleDaily(ctx, result.nextRunAtMs)
                    Result.success()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Never let a bug break the daily chain: record a code (no message text: it could hold data), reschedule.
            SyncGraph.log.info("event=sync_run_crash type=${e.javaClass.simpleName}")
            val now = System.currentTimeMillis()
            val s = store.load()
            val next = NextRun.afterOrFallback(now, s.scanCron ?: NextRun.FALLBACK_CRON, s.scanZone ?: NextRun.FALLBACK_ZONE).atMs
            store.save(s.copy(phase = SyncPhase.FAILED, lastError = SyncError("INTERNAL_ERROR", now), nextRunAtMs = next))
            Scheduler.scheduleDaily(ctx, next)
            Result.success()
        }
    }

    /** Only used when an expedited "Sync now" runs as a foreground service (Android 11 and older). */
    override suspend fun getForegroundInfo(): ForegroundInfo {
        val ctx = applicationContext
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val notification = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Sync", NotificationManager.IMPORTANCE_LOW))
            Notification.Builder(ctx, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(ctx)
        }.setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("Syncing bank SMS")
            .setOngoing(true)
            .build()
        return ForegroundInfo(NOTIFICATION_ID, notification)
    }

    companion object {
        private const val CHANNEL_ID = "hishaab_sync"
        private const val NOTIFICATION_ID = 4201
    }
}
