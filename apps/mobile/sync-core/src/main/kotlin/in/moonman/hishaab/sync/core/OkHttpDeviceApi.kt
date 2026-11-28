package `in`.moonman.hishaab.sync.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.io.InterruptedIOException

/**
 * [DeviceApi] over OkHttp with `Authorization: Bearer hdt_…`. Plain JVM code, so it is tested on the laptop.
 * Never logs bodies or tokens (H-3); error results carry only status and code.
 */
class OkHttpDeviceApi(
    apiBase: String,
    private val deviceToken: String,
    private val client: OkHttpClient,
) : DeviceApi {
    private val base = apiBase.trimEnd('/')

    override fun config(): ApiResult<DeviceConfig> = call(get("/api/v1/device/config")) { o ->
        DeviceConfig(
            senderAllowlist = o["senderAllowlist"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty(),
            scanCron = o.string("scanCron") ?: NextRun.FALLBACK_CRON,
            scanZone = o.string("scanZone") ?: NextRun.FALLBACK_ZONE,
            backfillDays = (o["backfillDays"] as? JsonPrimitive)?.int ?: DEFAULT_BACKFILL_DAYS,
            cursorMs = (o["cursorMs"] as? JsonPrimitive)?.longOrNull,
        )
    }

    override fun ingest(batch: List<InboxSms>): ApiResult<IngestResult> {
        // H-9: sender and body exactly as read; the id is computed from the same untouched values.
        val payload = buildJsonObject {
            put("messages", buildJsonArray {
                batch.forEach { m ->
                    add(buildJsonObject {
                        put("id", m.id)
                        put("sender", m.sender)
                        put("body", m.body)
                        put("receivedAtMs", m.receivedAtMs)
                    })
                }
            })
        }
        return call(send("POST", "/api/v1/ingest/sms", payload)) { o ->
            IngestResult(
                accepted = o.strings("accepted"),
                duplicate = o.strings("duplicate"),
                rejected = o["rejected"]?.jsonArray?.map {
                    val r = it.jsonObject
                    Rejection(r.string("id") ?: "", r.string("reason") ?: "UNKNOWN")
                }.orEmpty(),
                cursorMs = (o["cursorMs"] as? JsonPrimitive)?.longOrNull,
            )
        }
    }

    override fun updateFcmToken(token: String): ApiResult<Unit> =
        call(send("PATCH", "/api/v1/devices/me", buildJsonObject { put("fcmToken", token) })) { }

    private fun get(path: String) = Request.Builder().url(base + path).get().auth().build()

    private fun send(method: String, path: String, body: JsonElement) =
        Request.Builder().url(base + path).method(method, body.toString().toRequestBody(JSON)).auth().build()

    private fun Request.Builder.auth() = header("Authorization", "Bearer $deviceToken").header("Accept", "application/json")

    private fun <T> call(request: Request, parse: (JsonObject) -> T): ApiResult<T> {
        val response = try {
            client.newCall(request).execute()
        } catch (e: InterruptedIOException) {
            return ApiResult.Retryable("TIMEOUT")
        } catch (e: IOException) {
            return ApiResult.Retryable("NETWORK")
        }
        return response.use { r -> map(r, parse) }
    }

    private fun <T> map(r: Response, parse: (JsonObject) -> T): ApiResult<T> {
        val text = try {
            r.body?.string() ?: ""
        } catch (e: IOException) {
            return ApiResult.Retryable("NETWORK")
        }
        val status = r.code
        return when {
            status in 200..299 -> try {
                val o = if (text.isBlank()) JsonObject(emptyMap()) else Json.parseToJsonElement(text).jsonObject
                ApiResult.Ok(parse(o))
            } catch (e: RuntimeException) {
                ApiResult.Failed(status, "BAD_RESPONSE")
            }
            status == 401 -> ApiResult.Unauthorized
            status == 429 -> ApiResult.Retryable("HTTP_429", retryAfterMs(r))
            status >= 500 -> ApiResult.Retryable("HTTP_$status", retryAfterMs(r))
            else -> ApiResult.Failed(status, problemCode(r, text) ?: "HTTP_$status")
        }
    }

    /** H-8: branch on the problem `code`, never on the text. */
    private fun problemCode(r: Response, text: String): String? {
        val type = r.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase()
        if (type != "application/problem+json") return null
        return try {
            Json.parseToJsonElement(text).jsonObject.string("code")?.takeIf { it.isNotBlank() }
        } catch (e: RuntimeException) {
            null
        }
    }

    private fun retryAfterMs(r: Response): Long? = r.header("Retry-After")?.trim()?.toLongOrNull()?.let { it * 1000 }

    private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString && it !is JsonNull }?.content
    private fun JsonObject.strings(key: String): List<String> = this[key]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()

    companion object {
        private val JSON = "application/json; charset=utf-8".toMediaType()
        const val DEFAULT_BACKFILL_DAYS: Int = 31
    }
}
