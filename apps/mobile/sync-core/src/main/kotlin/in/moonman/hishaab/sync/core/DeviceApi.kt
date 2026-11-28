package `in`.moonman.hishaab.sync.core

/** `GET /api/v1/device/config` (BACKEND-FOR-ANDROID §6). */
data class DeviceConfig(
    val senderAllowlist: List<String>,
    val scanCron: String,
    val scanZone: String,
    val backfillDays: Int,
    /** Newest message time the server holds from this phone; null before the first upload. */
    val cursorMs: Long?,
)

data class Rejection(val id: String, val reason: String)

/** `POST /api/v1/ingest/sms` response. */
data class IngestResult(
    val accepted: List<String>,
    val duplicate: List<String>,
    val rejected: List<Rejection>,
    val cursorMs: Long?,
)

/** Results as values, not exceptions (SPEC §2.4). */
sealed interface ApiResult<out T> {
    data class Ok<T>(val value: T) : ApiResult<T>

    /** 401: the device token was revoked (or never valid). */
    data object Unauthorized : ApiResult<Nothing>

    /** Network error, timeout, 5xx or 429: worth retrying later. */
    data class Retryable(val code: String, val retryAfterMs: Long? = null) : ApiResult<Nothing>

    /** Any other answer: a bug or a contract change. Not retried. `code` from problem+json, else HTTP_<status>. */
    data class Failed(val status: Int, val code: String) : ApiResult<Nothing>
}

/** The three device-token calls (SPEC §4.4). The device token never leaves Kotlin (H-5). */
interface DeviceApi {
    fun config(): ApiResult<DeviceConfig>
    fun ingest(batch: List<InboxSms>): ApiResult<IngestResult>
    fun updateFcmToken(token: String): ApiResult<Unit>
}
