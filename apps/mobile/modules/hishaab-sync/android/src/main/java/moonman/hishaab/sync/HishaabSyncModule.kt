package moonman.hishaab.sync

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.view.WindowManager
import `in`.moonman.hishaab.sync.auth.GoogleSignIn
import `in`.moonman.hishaab.sync.core.ApiResult
import `in`.moonman.hishaab.sync.core.BridgeMaps
import `in`.moonman.hishaab.sync.core.DroppedList
import `in`.moonman.hishaab.sync.core.ForcedUpload
import `in`.moonman.hishaab.sync.core.InboxSms
import `in`.moonman.hishaab.sync.core.InboxUnavailableException
import `in`.moonman.hishaab.sync.core.OkHttpDeviceApi
import `in`.moonman.hishaab.sync.core.SenderSummaries
import `in`.moonman.hishaab.sync.core.SyncCore
import `in`.moonman.hishaab.sync.core.SyncError
import `in`.moonman.hishaab.sync.core.SyncPhase
import `in`.moonman.hishaab.sync.core.UploadFilter
import `in`.moonman.hishaab.sync.core.UploadPreview
import `in`.moonman.hishaab.sync.inbox.InboxReader
import `in`.moonman.hishaab.sync.store.SyncEvents
import `in`.moonman.hishaab.sync.worker.Scheduler
import `in`.moonman.hishaab.sync.worker.SyncGraph
import expo.modules.interfaces.permissions.PermissionsResponse
import expo.modules.interfaces.permissions.PermissionsStatus
import expo.modules.kotlin.exception.CodedException
import expo.modules.kotlin.functions.Coroutine
import expo.modules.kotlin.modules.Module
import expo.modules.kotlin.modules.ModuleDefinition
import expo.modules.kotlin.records.Field
import expo.modules.kotlin.records.Record
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/** `configure({apiBase, deviceToken, deviceId})` (SPEC §4.7). */
class ConfigureOptions : Record {
  @Field val apiBase: String = ""
  @Field val deviceToken: String = ""
  @Field val deviceId: String = ""
}

/**
 * Why this package (decision 2026-11-28): Expo autolinking writes this class name verbatim into generated Kotlin
 * (ExpoModulesPackageList.kt) without escaping keywords, so a package segment named `in` breaks the build.
 * Only this entry class lives outside `in.moonman.hishaab.sync`; the app id stays `in.moonman.hishaab`.
 *
 * The Expo bridge for the sync worker (SPEC §4.7, SPEC-M023). Every function returns plain JSON-able values;
 * errors reach JS as `{code, message}` (R-M023-4). Nothing here returns an SMS body or a token (H-3, H-5),
 * except the Google ID token, which JS exchanges at once.
 */
class HishaabSyncModule : Module() {
  private val context: Context
    get() = appContext.reactContext?.applicationContext ?: throw CodedException("NO_CONTEXT", "app context not ready", null)

  override fun definition() = ModuleDefinition {
    Name("HishaabSync")

    // R-M022-9: status changes reach JS while it listens.
    Events("onStatus")
    OnStartObserving {
      SyncEvents.listener = { s -> sendEvent("onStatus", BridgeMaps.status(s, SyncGraph.rules().version)) }
    }
    OnStopObserving {
      SyncEvents.listener = null
    }

    // SPEC-M002 bring-up: proves JS → Kotlin works and sync-core is compiled in.
    Function("ping") {
      "pong · sync-core ${SyncCore.VERSION}"
    }

    // SPEC-M010: Google ID token from Credential Manager.
    AsyncFunction("googleIdToken") Coroutine { webClientId: String ->
      val activity = appContext.currentActivity ?: throw CodedException("CONFIG_ERROR", "no activity to show sign-in", null)
      GoogleSignIn.idToken(activity, webClientId)
    }

    // ---- Device registration (R-M023-1: the only way the device token reaches Kotlin; JS keeps no copy).
    AsyncFunction("configure") { opts: ConfigureOptions ->
      val base = opts.apiBase.trimEnd('/')
      if (!(base.startsWith("https://") || base.startsWith("http://localhost") || base.startsWith("http://127.0.0.1"))) {
        throw CodedException("INVALID_API_BASE", "API base must be https (or localhost in development)", null)
      }
      if (!opts.deviceToken.startsWith("hdt_") || opts.deviceId.isBlank()) {
        throw CodedException("INVALID_DEVICE", "device token or id missing", null)
      }
      SyncGraph.secrets(context).configure(base, opts.deviceToken, opts.deviceId)
      val store = SyncGraph.store(context)
      val s = store.load()
      if (s.phase == SyncPhase.NEEDS_SETUP) store.save(s.copy(phase = SyncPhase.IDLE, lastError = null))
      Scheduler.ensureScheduled(context)
      Unit
    }

    AsyncFunction("isConfigured") {
      SyncGraph.secrets(context).isConfigured()
    }

    AsyncFunction("getDeviceId") {
      SyncGraph.secrets(context).deviceId
    }

    // SPEC-M030 step 1: is the registration still good? Calls /device/config with the device token (which stays here).
    // Returns non-secret config only. A 401 means the phone was removed: forget the token, like a sync run does.
    AsyncFunction("checkDevice") {
      val secrets = SyncGraph.secrets(context)
      val token = secrets.deviceToken ?: throw CodedException("NOT_CONFIGURED", "phone not registered", null)
      val base = secrets.apiBase ?: throw CodedException("NOT_CONFIGURED", "phone not registered", null)
      when (val r = OkHttpDeviceApi(base, token, SyncGraph.http).config()) {
        is ApiResult.Ok -> mapOf(
          "backfillDays" to r.value.backfillDays,
          "senderAllowlist" to r.value.senderAllowlist,
          "cursorMs" to r.value.cursorMs,
        )
        ApiResult.Unauthorized -> {
          secrets.clearDevice()
          val store = SyncGraph.store(context)
          store.save(store.load().copy(phase = SyncPhase.NEEDS_SETUP, lastError = SyncError("DEVICE_REVOKED", System.currentTimeMillis())))
          throw CodedException("DEVICE_REVOKED", "device token revoked", null)
        }
        is ApiResult.Retryable -> throw CodedException(r.code, "try again later", null)
        is ApiResult.Failed -> throw CodedException(r.code, "device check failed", null)
      }
    }

    AsyncFunction("clearDevice") {
      SyncGraph.secrets(context).clearDevice()
      val store = SyncGraph.store(context)
      store.save(store.load().copy(phase = SyncPhase.NEEDS_SETUP, lastError = SyncError("DEVICE_REMOVED", System.currentTimeMillis())))
      Unit
    }

    // ---- Permissions and system settings.
    AsyncFunction("checkPermissions") Coroutine { ->
      mapOf(
        "sms" to permState(ask = false, Manifest.permission.READ_SMS),
        "notifications" to notificationState(),
        "batteryExempt" to batteryExempt(),
      )
    }

    AsyncFunction("requestSmsPermission") Coroutine { ->
      permState(ask = true, Manifest.permission.READ_SMS)
    }

    // SPEC-M030 step 6 (Android 13+ asks; older versions just report the current state).
    AsyncFunction("requestNotificationPermission") Coroutine { ->
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) permState(ask = true, Manifest.permission.POST_NOTIFICATIONS)
      else notificationState()
    }

    AsyncFunction("openBatterySettings") {
      val pkg = context.packageName
      val direct = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$pkg"))
      val list = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
      startFirstAvailable(direct, list)
      Unit
    }

    AsyncFunction("openAppSettings") {
      startFirstAvailable(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
      Unit
    }

    // SPEC-M050 R-M050-3: with app lock on, hide the app in the recent-apps view (and block screenshots).
    AsyncFunction("setSecureScreen") { on: Boolean ->
      val activity = appContext.currentActivity ?: throw CodedException("NO_ACTIVITY", "no activity", null)
      activity.runOnUiThread {
        if (on) activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
      }
      Unit
    }

    // ---- Senders and previews: built on the phone, never sent anywhere (R-M030-3).
    AsyncFunction("listSenders") { days: Int ->
      SenderSummaries.of(readInbox(days)).map(BridgeMaps::sender)
    }

    AsyncFunction("getTickedSenders") {
      SyncGraph.store(context).load().tickedSenders.sorted()
    }

    AsyncFunction("setTickedSenders") { middleParts: List<String> ->
      SyncGraph.store(context).setTickedSenders(normaliseSenders(middleParts))
      Unit
    }

    // `tickedSenders` (SPEC-M030 step 4): preview a selection before it is saved, so nothing is stored (and no run
    // can upload) until you confirm. Null = the saved selection.
    AsyncFunction("previewUpload") { days: Int, tickedSenders: List<String>? ->
      val filter = tickedSenders?.let { UploadFilter(SyncGraph.rules(), normaliseSenders(it), listOf(UploadFilter.SERVER_ALLOW_ALL)) } ?: currentFilter()
      BridgeMaps.preview(UploadPreview.of(filter, readInbox(days)))
    }

    // ---- Runs and status.
    AsyncFunction("syncNow") {
      Scheduler.syncNow(context)
      Unit
    }

    AsyncFunction("ensureScheduled") {
      mapOf("nextRunAtMs" to Scheduler.ensureScheduled(context))
    }

    AsyncFunction("getStatus") {
      BridgeMaps.status(SyncGraph.store(context).load(), SyncGraph.rules().version)
    }

    AsyncFunction("getRejected") {
      SyncGraph.store(context).load().rejected.asReversed().map(BridgeMaps::rejected)
    }

    AsyncFunction("getDropped") { days: Int ->
      DroppedList.of(currentFilter(), readInbox(days), SyncGraph.store(context).load()).map(BridgeMaps::dropped)
    }

    // Q-M6: one dropped message, on your confirmation. Errors by code (ForcedUpload).
    AsyncFunction("uploadDroppedAnyway") { id: String, days: Int ->
      val secrets = SyncGraph.secrets(context)
      val token = secrets.deviceToken
      val base = secrets.apiBase
      val api = if (token != null && base != null) OkHttpDeviceApi(base, token, SyncGraph.http) else null
      val result = ForcedUpload.upload(id, readInbox(days), SyncGraph.rules(), api, SyncGraph.store(context), SyncGraph.lock, System::currentTimeMillis)
      SyncGraph.log.info("event=forced_upload result=${result.javaClass.simpleName}")
      when (result) {
        is ForcedUpload.Result.Uploaded -> mapOf("duplicate" to result.duplicate)
        is ForcedUpload.Result.Failed -> throw CodedException(result.code, "upload anyway failed", null)
      }
    }

    AsyncFunction("getForcedUploads") {
      SyncGraph.store(context).load().forcedUploads.asReversed().map(BridgeMaps::forced)
    }

    // SPEC-M040: the FCM token is sent by Kotlin, because PATCH /devices/me needs the device token.
    AsyncFunction("updateFcmToken") { fcmToken: String ->
      val secrets = SyncGraph.secrets(context)
      val token = secrets.deviceToken ?: throw CodedException("NOT_CONFIGURED", "phone not registered", null)
      val base = secrets.apiBase ?: throw CodedException("NOT_CONFIGURED", "phone not registered", null)
      when (val r = OkHttpDeviceApi(base, token, SyncGraph.http).updateFcmToken(fcmToken)) {
        is ApiResult.Ok -> Unit
        ApiResult.Unauthorized -> throw CodedException("DEVICE_REVOKED", "device token revoked", null)
        is ApiResult.Retryable -> throw CodedException(r.code, "try again later", null)
        is ApiResult.Failed -> throw CodedException(r.code, "update failed", null)
      }
    }
  }

  private fun normaliseSenders(parts: List<String>): Set<String> =
    parts.map { it.trim().uppercase() }.filter { it.isNotEmpty() }.toSet()

  private fun readInbox(days: Int): List<InboxSms> {
    if (days !in 1..MAX_DAYS) throw CodedException("INVALID_DAYS", "days must be 1..$MAX_DAYS", null)
    if (context.checkSelfPermission(Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED) {
      throw CodedException("SMS_PERMISSION_MISSING", "READ_SMS not granted", null)
    }
    return try {
      InboxReader(context).read(System.currentTimeMillis() - days * DAY_MS)
    } catch (e: InboxUnavailableException) {
      throw CodedException("SMS_PERMISSION_MISSING", "inbox not readable", null)
    }
  }

  /** The filter as a run would apply it. The server allowlist is `["*"]` today (backend Q-8); a run uses the live one. */
  private fun currentFilter(): UploadFilter =
    UploadFilter(SyncGraph.rules(), SyncGraph.store(context).load().tickedSenders, listOf(UploadFilter.SERVER_ALLOW_ALL))

  /** 'granted' | 'denied' | 'blocked' (denied and Android will not ask again). */
  private suspend fun permState(ask: Boolean, permission: String): String {
    val permissions = appContext.permissions ?: throw CodedException("NO_PERMISSIONS_MODULE", "permissions unavailable", null)
    val response: PermissionsResponse? = suspendCancellableCoroutine { cont ->
      val listener = expo.modules.interfaces.permissions.PermissionsResponseListener { result -> cont.resume(result[permission]) }
      if (ask) permissions.askForPermissions(listener, permission) else permissions.getPermissions(listener, permission)
    }
    return when {
      response == null -> "denied"
      response.status == PermissionsStatus.GRANTED -> "granted"
      !response.canAskAgain -> "blocked"
      else -> "denied"
    }
  }

  private fun notificationState(): String {
    val nm = context.getSystemService(NotificationManager::class.java)
    val enabled = nm?.areNotificationsEnabled() ?: false
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
      context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
    ) {
      return "denied"
    }
    return if (enabled) "granted" else "denied"
  }

  private fun batteryExempt(): Boolean {
    val pm = context.getSystemService(PowerManager::class.java) ?: return false
    return pm.isIgnoringBatteryOptimizations(context.packageName)
  }

  private fun startFirstAvailable(vararg intents: Intent) {
    for (intent in intents) {
      intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      try {
        context.startActivity(intent)
        return
      } catch (e: android.content.ActivityNotFoundException) {
        // try the next one
      }
    }
    throw CodedException("NO_SETTINGS_SCREEN", "no settings screen available", null)
  }

  companion object {
    private const val DAY_MS = 86_400_000L
    private const val MAX_DAYS = 400
  }
}
