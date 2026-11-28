package `in`.moonman.hishaab.sync.worker

import android.content.Context
import android.util.Log
import `in`.moonman.hishaab.sync.core.FilterRules
import `in`.moonman.hishaab.sync.core.RunLock
import `in`.moonman.hishaab.sync.core.SyncLog
import `in`.moonman.hishaab.sync.store.DeviceSecrets
import `in`.moonman.hishaab.sync.store.PrefsSyncStateStore
import `in`.moonman.hishaab.sync.store.SecretStore
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** Process-wide singletons shared by the worker and the bridge. */
object SyncGraph {
    const val LOG_TAG = "HishaabSync"

    /** One run at a time in this process (R-M022-1). */
    val lock = RunLock()

    /** INFO lines from SyncRun: counts and codes only (H-3). */
    val log = SyncLog { Log.i(LOG_TAG, it) }

    val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .callTimeout(120, TimeUnit.SECONDS)
            .build()
    }

    @Volatile private var rules: FilterRules? = null
    @Volatile private var secrets: DeviceSecrets? = null
    @Volatile private var store: PrefsSyncStateStore? = null

    fun rules(): FilterRules = rules ?: synchronized(this) { rules ?: FilterRules.load().also { rules = it } }

    fun secrets(context: Context): DeviceSecrets =
        secrets ?: synchronized(this) { secrets ?: DeviceSecrets(SecretStore(context.applicationContext)).also { secrets = it } }

    fun store(context: Context): PrefsSyncStateStore =
        store ?: synchronized(this) { store ?: PrefsSyncStateStore(context.applicationContext).also { store = it } }
}
