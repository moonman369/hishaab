package `in`.moonman.hishaab.sync.core

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import okhttp3.OkHttpClient
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.util.concurrent.TimeUnit

/** The device API against a real local HTTP server (the JDK's), so headers, bodies and status codes are real. */
class OkHttpDeviceApiTest {
    private lateinit var server: HttpServer
    private val requests = mutableListOf<Triple<String, Map<String, String>, String>>()
    private var reply: (HttpExchange) -> Unit = { respond(it, 200, "{}") }

    private fun respond(ex: HttpExchange, status: Int, body: String, type: String = "application/json", headers: Map<String, String> = emptyMap()) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        ex.responseHeaders.add("Content-Type", type)
        headers.forEach { (k, v) -> ex.responseHeaders.add(k, v) }
        ex.sendResponseHeaders(status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
        if (bytes.isNotEmpty()) ex.responseBody.use { it.write(bytes) } else ex.close()
    }

    @BeforeEach
    fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            val body = ex.requestBody.readBytes().toString(Charsets.UTF_8)
            val headers = mapOf(
                "Authorization" to (ex.requestHeaders.getFirst("Authorization") ?: ""),
                "Content-Type" to (ex.requestHeaders.getFirst("Content-Type") ?: ""),
            )
            synchronized(requests) { requests += Triple("${ex.requestMethod} ${ex.requestURI.path}", headers, body) }
            reply(ex)
        }
        server.start()
    }

    @AfterEach
    fun stop() = server.stop(0)

    private fun api(readTimeoutMs: Long = 2000) = OkHttpDeviceApi(
        "http://127.0.0.1:${server.address.port}/",
        "hdt_test_token",
        OkHttpClient.Builder().readTimeout(readTimeoutMs, TimeUnit.MILLISECONDS).connectTimeout(2, TimeUnit.SECONDS).build(),
    )

    @Test
    fun configIsReadWithTheDeviceToken() {
        reply = { respond(it, 200, """{"senderAllowlist":["*"],"scanCron":"0 0 22 * * *","scanZone":"Asia/Kolkata","backfillDays":31,"cursorMs":null}""") }
        val r = api().config()
        assertEquals(ApiResult.Ok(DeviceConfig(listOf("*"), "0 0 22 * * *", "Asia/Kolkata", 31, null)), r)
        assertEquals("GET /api/v1/device/config", requests.single().first)
        assertEquals("Bearer hdt_test_token", requests.single().second["Authorization"])
    }

    @Test
    fun ingestSendsTheBodyByteForByteAndParsesTheResult() {
        val sms = InboxSms("VM-SBIINB-S", "Dear Customer,\r\nYour A/c X0000 is credited by ₹1,23,456.78   \"quoted\"\n-SBI ", 1_763_312_345_678L)
        reply = { respond(it, 200, """{"accepted":["${sms.id}"],"duplicate":[],"rejected":[],"cursorMs":1763312345678}""") }
        val r = api().ingest(listOf(sms))

        assertEquals(ApiResult.Ok(IngestResult(listOf(sms.id), emptyList(), emptyList(), 1_763_312_345_678L)), r)
        val (line, headers, body) = requests.single()
        assertEquals("POST /api/v1/ingest/sms", line)
        assertEquals(true, headers["Content-Type"]?.startsWith("application/json"))
        val m = Json.parseToJsonElement(body).jsonObject.getValue("messages").jsonArray.single().jsonObject
        assertEquals(sms.sender, m.getValue("sender").jsonPrimitive.content)
        assertEquals(sms.body, m.getValue("body").jsonPrimitive.content)
        assertEquals(sms.receivedAtMs, m.getValue("receivedAtMs").jsonPrimitive.long)
        // The server recomputes the id from what it received: it must match.
        assertEquals(SmsId.of(m.getValue("sender").jsonPrimitive.content, m.getValue("body").jsonPrimitive.content, sms.receivedAtMs), m.getValue("id").jsonPrimitive.content)
    }

    @Test
    fun rejectionsAreParsed() {
        reply = { respond(it, 200, """{"accepted":[],"duplicate":["b"],"rejected":[{"id":"a","reason":"SENDER_NOT_ALLOWED"}],"cursorMs":5}""") }
        assertEquals(ApiResult.Ok(IngestResult(emptyList(), listOf("b"), listOf(Rejection("a", "SENDER_NOT_ALLOWED")), 5)), api().ingest(listOf(InboxSms("AX-AXISBK-S", "x", 1))))
    }

    @Test
    fun unauthorizedIs401() {
        reply = { respond(it, 401, """{"status":401,"code":"UNAUTHORIZED","title":"x"}""", "application/problem+json") }
        assertEquals(ApiResult.Unauthorized, api().config())
    }

    @Test
    fun serverErrorsAnd429AreRetryable() {
        reply = { respond(it, 503, "<html>down</html>", "text/html") }
        assertEquals(ApiResult.Retryable("HTTP_503"), api().config())
        reply = { respond(it, 429, "", headers = mapOf("Retry-After" to "30")) }
        assertEquals(ApiResult.Retryable("HTTP_429", 30_000L), api().config())
    }

    @Test
    fun otherErrorsCarryTheProblemCode() {
        reply = { respond(it, 400, """{"status":400,"code":"BATCH_TOO_LARGE","title":"Bad Request"}""", "application/problem+json; charset=utf-8") }
        assertEquals(ApiResult.Failed(400, "BATCH_TOO_LARGE"), api().ingest(listOf(InboxSms("AX-AXISBK-S", "x", 1))))
        reply = { respond(it, 403, "forbidden", "text/plain") }
        assertEquals(ApiResult.Failed(403, "HTTP_403"), api().config())
    }

    @Test
    fun timeoutAndRefusedConnectionAreRetryable() {
        reply = { ex -> Thread.sleep(1500); respond(ex, 200, "{}") }
        assertEquals(ApiResult.Retryable("TIMEOUT"), api(readTimeoutMs = 300).config())
        val port = server.address.port
        server.stop(0)
        val dead = OkHttpDeviceApi("http://127.0.0.1:$port", "hdt_x", OkHttpClient.Builder().connectTimeout(1, TimeUnit.SECONDS).build())
        assertEquals(true, dead.config() is ApiResult.Retryable)
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).also { it.start() }
    }

    @Test
    fun fcmTokenIsPatched() {
        reply = { respond(it, 204, "") }
        assertEquals(ApiResult.Ok(Unit), api().updateFcmToken("fcm-abc"))
        assertEquals("PATCH /api/v1/devices/me", requests.single().first)
        assertEquals("""{"fcmToken":"fcm-abc"}""", requests.single().third)
    }

    @Test
    fun garbageOn200IsFailedNotCrash() {
        reply = { respond(it, 200, "not json") }
        assertEquals(ApiResult.Failed(200, "BAD_RESPONSE"), api().config())
    }
}
