package `in`.moonman.hishaab.sync.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** SPEC §4.7 `SyncStatus.state`. */
enum class SyncPhase { NEEDS_SETUP, IDLE, RUNNING, RETRYING, FAILED }

data class SyncError(val code: String, val atMs: Long)

/** SPEC §4.7 `RunCounts`. */
data class RunCounts(
    val read: Int = 0,
    val dropped: Map<DropReason, Int> = emptyMap(),
    val uploaded: Int = 0,
    val accepted: Int = 0,
    val duplicate: Int = 0,
    val rejected: Int = 0,
    val batches: Int = 0,
    /** Batches sent so far in this run (progress for the backfill screen, SPEC-M030 step 7). */
    val batchesDone: Int = 0,
)

/** A message the server rejected. Never holds the body (R-M022-6). */
data class RejectedItem(val id: String, val sender: String, val receivedAtMs: Long, val reason: String)

/**
 * Everything the worker keeps between runs (SPEC-M022 `SyncStateStore`). Persisted as JSON; holds no
 * token (those live in the Keystore-backed SecretStore) and no message body.
 */
data class SyncState(
    val phase: SyncPhase = SyncPhase.NEEDS_SETUP,
    val lastRunAtMs: Long? = null,
    val lastSuccessAtMs: Long? = null,
    val nextRunAtMs: Long? = null,
    val lastError: SyncError? = null,
    val lastRun: RunCounts? = null,
    /** Newest inbox date evaluated in a run where every batch succeeded (R-M020-4). */
    val scannedThroughMs: Long? = null,
    /** Filter-rules version of the last fully successful run; a different current version re-reads the backfill. */
    val rulesVersionAtLastSuccess: Int? = null,
    /** Middle parts you ticked in setup (SPEC-M030). Empty = upload nothing (R-M021-2). */
    val tickedSenders: Set<String> = emptySet(),
    /**
     * Ticked senders at the last fully successful run. A sender ticked since then makes the next run re-read the
     * backfill window once (decision 2026-12-02), so its older messages are not missed. Null = unknown: re-read once.
     */
    val tickedAtLastSuccess: Set<String>? = null,
    /** Last 50, oldest first. */
    val rejected: List<RejectedItem> = emptyList(),
    /** Last schedule read from the server, used when the server cannot be reached. */
    val scanCron: String? = null,
    val scanZone: String? = null,
    /** Messages you uploaded although the filter dropped them (Q-M6). Last 50, oldest first; no bodies. */
    val forcedUploads: List<ForcedUploadRecord> = emptyList(),
) {
    /** Never print sender lists (H-3). */
    override fun toString(): String =
        "SyncState(phase=$phase, lastRunAtMs=$lastRunAtMs, lastSuccessAtMs=$lastSuccessAtMs, nextRunAtMs=$nextRunAtMs, " +
            "lastError=$lastError, lastRun=$lastRun, scannedThroughMs=$scannedThroughMs, ticked=${tickedSenders.size}, rejected=${rejected.size}, forced=${forcedUploads.size})"

    companion object {
        const val MAX_REJECTED: Int = 50
    }
}

/** JSON form of [SyncState] for SharedPreferences. Unknown or broken input gives a fresh state, never a crash. */
object SyncStateCodec {
    fun encode(s: SyncState): String = buildJsonObject {
        put("v", 1)
        put("phase", s.phase.name)
        putNullable("lastRunAtMs", s.lastRunAtMs)
        putNullable("lastSuccessAtMs", s.lastSuccessAtMs)
        putNullable("nextRunAtMs", s.nextRunAtMs)
        put("lastError", s.lastError?.let { e -> buildJsonObject { put("code", e.code); put("atMs", e.atMs) } } ?: JsonNull)
        put("lastRun", s.lastRun?.let(::countsJson) ?: JsonNull)
        putNullable("scannedThroughMs", s.scannedThroughMs)
        put("rulesVersionAtLastSuccess", s.rulesVersionAtLastSuccess?.let(::JsonPrimitive) ?: JsonNull)
        put("tickedSenders", buildJsonArray { s.tickedSenders.sorted().forEach { add(JsonPrimitive(it)) } })
        put("tickedAtLastSuccess", s.tickedAtLastSuccess?.let { set -> buildJsonArray { set.sorted().forEach { add(JsonPrimitive(it)) } } } ?: JsonNull)
        put("rejected", buildJsonArray {
            s.rejected.forEach { r ->
                add(buildJsonObject { put("id", r.id); put("sender", r.sender); put("receivedAtMs", r.receivedAtMs); put("reason", r.reason) })
            }
        })
        put("scanCron", s.scanCron?.let(::JsonPrimitive) ?: JsonNull)
        put("scanZone", s.scanZone?.let(::JsonPrimitive) ?: JsonNull)
        put("forcedUploads", buildJsonArray {
            s.forcedUploads.forEach { f ->
                add(buildJsonObject { put("id", f.id); put("sender", f.sender); put("receivedAtMs", f.receivedAtMs); put("reason", f.reason.name); put("atMs", f.atMs) })
            }
        })
    }.toString()

    fun decode(text: String?): SyncState {
        if (text.isNullOrBlank()) return SyncState()
        return try {
            val o = Json.parseToJsonElement(text).jsonObject
            SyncState(
                phase = SyncPhase.valueOf(o.str("phase") ?: SyncPhase.NEEDS_SETUP.name),
                lastRunAtMs = o.lng("lastRunAtMs"),
                lastSuccessAtMs = o.lng("lastSuccessAtMs"),
                nextRunAtMs = o.lng("nextRunAtMs"),
                lastError = (o["lastError"] as? JsonObject)?.let { SyncError(it.getValue("code").jsonPrimitive.content, it.getValue("atMs").jsonPrimitive.long) },
                lastRun = (o["lastRun"] as? JsonObject)?.let(::countsOf),
                scannedThroughMs = o.lng("scannedThroughMs"),
                rulesVersionAtLastSuccess = (o["rulesVersionAtLastSuccess"] as? JsonPrimitive)?.intOrNull,
                tickedSenders = o["tickedSenders"]?.jsonArray?.map { it.jsonPrimitive.content }?.toSet().orEmpty(),
                tickedAtLastSuccess = (o["tickedAtLastSuccess"] as? JsonArray)?.map { it.jsonPrimitive.content }?.toSet(),
                rejected = o["rejected"]?.jsonArray?.map {
                    val r = it.jsonObject
                    RejectedItem(r.getValue("id").jsonPrimitive.content, r.getValue("sender").jsonPrimitive.content, r.getValue("receivedAtMs").jsonPrimitive.long, r.getValue("reason").jsonPrimitive.content)
                }.orEmpty(),
                scanCron = o.str("scanCron"),
                scanZone = o.str("scanZone"),
                forcedUploads = o["forcedUploads"]?.jsonArray?.mapNotNull {
                    val f = it.jsonObject
                    val reason = DropReason.entries.firstOrNull { r -> r.name == f["reason"]?.jsonPrimitive?.content } ?: return@mapNotNull null
                    ForcedUploadRecord(f.getValue("id").jsonPrimitive.content, f.getValue("sender").jsonPrimitive.content, f.getValue("receivedAtMs").jsonPrimitive.long, reason, f.getValue("atMs").jsonPrimitive.long)
                }.orEmpty(),
            )
        } catch (e: RuntimeException) {
            SyncState()
        }
    }

    private fun countsJson(c: RunCounts): JsonElement = buildJsonObject {
        put("read", c.read)
        put("dropped", buildJsonObject { c.dropped.toSortedMap().forEach { (k, v) -> put(k.name, v) } })
        put("uploaded", c.uploaded)
        put("accepted", c.accepted)
        put("duplicate", c.duplicate)
        put("rejected", c.rejected)
        put("batches", c.batches)
        put("batchesDone", c.batchesDone)
    }

    private fun countsOf(o: JsonObject) = RunCounts(
        read = o.getValue("read").jsonPrimitive.int,
        dropped = o["dropped"]?.jsonObject?.mapNotNull { (k, v) ->
            DropReason.entries.firstOrNull { it.name == k }?.let { it to v.jsonPrimitive.int }
        }?.toMap().orEmpty(),
        uploaded = o.getValue("uploaded").jsonPrimitive.int,
        accepted = o.getValue("accepted").jsonPrimitive.int,
        duplicate = o.getValue("duplicate").jsonPrimitive.int,
        rejected = o.getValue("rejected").jsonPrimitive.int,
        batches = o.getValue("batches").jsonPrimitive.int,
        batchesDone = (o["batchesDone"] as? JsonPrimitive)?.intOrNull ?: 0,
    )

    private fun kotlinx.serialization.json.JsonObjectBuilder.putNullable(key: String, v: Long?) {
        put(key, v?.let(::JsonPrimitive) ?: JsonNull)
    }

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun JsonObject.lng(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull
}
