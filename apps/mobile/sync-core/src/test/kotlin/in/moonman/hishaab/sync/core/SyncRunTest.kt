package `in`.moonman.hishaab.sync.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDateTime
import java.time.ZoneId

/** SPEC-M022 acceptance tests on the run itself: fake inbox, fake server, in-memory store. Synthetic bodies. */
class SyncRunTest {
    private val ist = ZoneId.of("Asia/Kolkata")
    private fun at(s: String) = LocalDateTime.parse(s).atZone(ist).toInstant().toEpochMilli()
    private val now = at("2026-11-17T22:00:05")
    private val rules = FilterRules.load()

    private fun debit(i: Int, t: Long) = InboxSms("AX-AXISBK-S", "INR $i.00 debited from A/c XX0000 on 17-11-26 ref 6000$i", t)
    private fun otp(i: Int, t: Long) = InboxSms("AX-AXISBK-S", "${100000 + i} is your OTP for login. Do not share.", t)

    class FakeInbox(var messages: List<InboxSms>) : Inbox {
        val reads = mutableListOf<Long>()
        override fun read(sinceMs: Long): List<InboxSms> {
            reads += sinceMs
            return messages.filter { it.receivedAtMs >= sinceMs }.sortedBy { it.receivedAtMs }
        }
    }

    class MemoryStore(var state: SyncState = SyncState(tickedSenders = setOf("AXISBK"))) : SyncStateStore {
        val saved = mutableListOf<SyncState>()
        override fun load() = state
        override fun save(state: SyncState) {
            this.state = state
            saved += state
        }
    }

    /** A server that remembers ids, answers duplicates, and can be told to fail a given batch. */
    class FakeServer(
        var configResult: () -> ApiResult<DeviceConfig> = { ApiResult.Ok(DeviceConfig(listOf("*"), "0 0 22 * * *", "Asia/Kolkata", 31, null)) },
        var onBatch: (Int, List<InboxSms>) -> ApiResult<IngestResult>? = { _, _ -> null },
    ) : DeviceApi {
        val stored = linkedSetOf<String>()
        val batches = mutableListOf<List<InboxSms>>()
        var cursorMs: Long? = null
        override fun config(): ApiResult<DeviceConfig> = when (val r = configResult()) {
            is ApiResult.Ok -> ApiResult.Ok(r.value.copy(cursorMs = r.value.cursorMs ?: cursorMs))
            else -> r
        }
        override fun ingest(batch: List<InboxSms>): ApiResult<IngestResult> {
            batches += batch
            onBatch(batches.size, batch)?.let { return it }
            val (dup, new) = batch.partition { it.id in stored }
            new.forEach { stored += it.id }
            cursorMs = listOfNotNull(cursorMs, batch.maxOfOrNull { it.receivedAtMs }).maxOrNull()
            return ApiResult.Ok(IngestResult(new.map { it.id }, dup.map { it.id }, emptyList(), cursorMs))
        }
        override fun updateFcmToken(token: String): ApiResult<Unit> = ApiResult.Ok(Unit)
    }

    private fun syncRun(inbox: Inbox, store: SyncStateStore, lock: RunLock = RunLock(), log: SyncLog = SyncLog.NONE) =
        SyncRun(inbox, store, rules, lock, clock = { now }, log = log)

    @Test
    fun AC_M022_1_250MessagesGoIn3BatchesOldestFirstAndEndIdle() {
        val msgs = (1..250).map { debit(it, now - 86_400_000L + it * 1000L) }.shuffled()
        val server = FakeServer()
        val store = MemoryStore()
        val r = syncRun(FakeInbox(msgs), store).run(server, true, 0) {}

        assertEquals(RunOutcome.DONE, r.outcome)
        assertEquals(listOf(100, 100, 50), server.batches.map { it.size })
        val times = server.batches.flatten().map { it.receivedAtMs }
        assertEquals(times.sorted(), times)
        assertEquals(SyncPhase.IDLE, store.state.phase)
        assertEquals(msgs.maxOf { it.receivedAtMs }, store.state.scannedThroughMs)
        assertEquals(RunCounts(read = 250, uploaded = 250, accepted = 250, duplicate = 0, rejected = 0, batches = 3, batchesDone = 3), store.state.lastRun)
        assertEquals(now, store.state.lastSuccessAtMs)
        assertEquals(at("2026-11-18T22:00:00"), r.nextRunAtMs)
    }

    @Test
    fun AC_M022_2_aFailedBatchStopsTheRunAndLeavesTheWindow() {
        val msgs = (1..250).map { debit(it, now - 86_400_000L + it * 1000L) }
        val server = FakeServer(onBatch = { n, _ -> if (n == 2) ApiResult.Retryable("TIMEOUT") else null })
        val store = MemoryStore(SyncState(tickedSenders = setOf("AXISBK"), scannedThroughMs = now - 5 * 86_400_000L, rulesVersionAtLastSuccess = rules.version))
        val r = syncRun(FakeInbox(msgs), store).run(server, true, 0) {}

        assertEquals(RunOutcome.RETRY, r.outcome)
        assertEquals(2, server.batches.size, "batch 3 must not be sent")
        assertEquals(now - 5 * 86_400_000L, store.state.scannedThroughMs)
        assertEquals(SyncPhase.RETRYING, store.state.phase)
        assertEquals("TIMEOUT", store.state.lastError?.code)
    }

    @Test
    fun AC_M022_3_uploadingTheSameMessagesTwiceGivesDuplicates() {
        val msgs = (1..20).map { debit(it, now - 3_600_000L + it * 1000L) }
        val server = FakeServer()
        val store = MemoryStore()
        val inbox = FakeInbox(msgs)
        syncRun(inbox, store).run(server, true, 0) {}
        val afterFirst = store.state
        syncRun(inbox, store).run(server, true, 0) {}

        assertEquals(20, store.state.lastRun?.duplicate)
        assertEquals(0, store.state.lastRun?.accepted)
        assertEquals(20, server.stored.size)
        assertEquals(afterFirst.scannedThroughMs, store.state.scannedThroughMs)
        assertEquals(SyncPhase.IDLE, store.state.phase)
    }

    @Test
    fun AC_M022_4_configUnauthorizedClearsTheDeviceAndNeedsSetup() {
        val server = FakeServer(configResult = { ApiResult.Unauthorized })
        val store = MemoryStore()
        var cleared = false
        val r = syncRun(FakeInbox(listOf(debit(1, now - 1000))), store).run(server, true, 0) { cleared = true }

        assertTrue(cleared)
        assertEquals(SyncPhase.NEEDS_SETUP, store.state.phase)
        assertEquals("DEVICE_REVOKED", store.state.lastError?.code)
        assertTrue(server.batches.isEmpty(), "no ingest call")
        assertEquals(RunOutcome.DONE, r.outcome)
    }

    @Test
    fun AC_M022_5_hashMismatchFailsTheRun() {
        val msgs = (1..150).map { debit(it, now - 3_600_000L + it * 1000L) }
        val server = FakeServer(onBatch = { n, b ->
            if (n == 1) ApiResult.Ok(IngestResult(b.drop(1).map { it.id }, emptyList(), listOf(Rejection(b.first().id, "HASH_MISMATCH")), null)) else null
        })
        val store = MemoryStore()
        val r = syncRun(FakeInbox(msgs), store).run(server, true, 0) {}

        assertEquals(SyncPhase.FAILED, store.state.phase)
        assertEquals("HASH_MISMATCH", store.state.lastError?.code)
        assertEquals(1, server.batches.size, "stops the run")
        assertNull(store.state.scannedThroughMs)
        assertEquals(RunOutcome.DONE, r.outcome, "no retry")
    }

    @Test
    fun AC_M022_6_senderNotAllowedIsRecordedWithoutBodyAndTheRunEndsIdle() {
        val msgs = (1..3).map { debit(it, now - 3_600_000L + it * 1000L) }
        val server = FakeServer(onBatch = { _, b ->
            ApiResult.Ok(IngestResult(b.drop(1).map { it.id }, emptyList(), listOf(Rejection(b.first().id, "SENDER_NOT_ALLOWED")), null))
        })
        val store = MemoryStore()
        syncRun(FakeInbox(msgs), store).run(server, true, 0) {}

        assertEquals(SyncPhase.IDLE, store.state.phase)
        val item = store.state.rejected.single()
        assertEquals(RejectedItem(msgs.first().id, "AX-AXISBK-S", msgs.first().receivedAtMs, "SENDER_NOT_ALLOWED"), item)
        assertFalse(SyncStateCodec.encode(store.state).contains("debited"), "no body anywhere in the stored state")
        assertEquals(1, store.state.lastRun?.rejected)
    }

    @Test
    fun AC_M022_7_whenTheNewestMessagesWereDroppedTheNextWindowStartsFromScannedThrough() {
        val serverCursor = at("2026-11-10T20:00:00")
        val newestOtp = at("2026-11-12T22:00:00")
        val msgs = listOf(debit(1, serverCursor), otp(1, at("2026-11-11T09:00:00")), otp(2, newestOtp))
        val server = FakeServer(configResult = { ApiResult.Ok(DeviceConfig(listOf("*"), "0 0 22 * * *", "Asia/Kolkata", 31, serverCursor)) })
        val store = MemoryStore(SyncState(tickedSenders = setOf("AXISBK"), scannedThroughMs = serverCursor, rulesVersionAtLastSuccess = rules.version))
        val inbox = FakeInbox(msgs)

        syncRun(inbox, store).run(server, true, 0) {}
        assertEquals(newestOtp, store.state.scannedThroughMs)
        assertEquals(mapOf(DropReason.OTP to 2), store.state.lastRun?.dropped)

        syncRun(inbox, store).run(server, true, 0) {}
        assertEquals(newestOtp - ReadWindow.OVERLAP_MS, inbox.reads.last(), "not from the older server cursor")
    }

    @Test
    fun R_M022_3_afterFiveAttemptsTheRunIsFailed() {
        val server = FakeServer(configResult = { ApiResult.Retryable("HTTP_503") })
        val store = MemoryStore()
        val run = syncRun(FakeInbox(emptyList()), store)
        for (attempt in 0..3) {
            assertEquals(RunOutcome.RETRY, run.run(server, true, attempt) {}.outcome)
            assertEquals(SyncPhase.RETRYING, store.state.phase)
        }
        assertEquals(RunOutcome.DONE, run.run(server, true, 4) {}.outcome)
        assertEquals(SyncPhase.FAILED, store.state.phase)
        assertEquals("HTTP_503", store.state.lastError?.code)
    }

    @Test
    fun step2_notConfiguredOrNoPermissionNeedsSetupWithoutRetry() {
        val store = MemoryStore()
        val r1 = syncRun(FakeInbox(emptyList()), store).run(null, true, 0) {}
        assertEquals(RunOutcome.DONE, r1.outcome)
        assertEquals("NOT_CONFIGURED", store.state.lastError?.code)

        val server = FakeServer()
        syncRun(FakeInbox(emptyList()), store).run(server, false, 0) {}
        assertEquals(SyncPhase.NEEDS_SETUP, store.state.phase)
        assertEquals("SMS_PERMISSION_MISSING", store.state.lastError?.code)

        val revokedInbox = Inbox { throw InboxUnavailableException("permission revoked") }
        syncRun(revokedInbox, store).run(server, true, 0) {}
        assertEquals("SMS_PERMISSION_MISSING", store.state.lastError?.code)
        assertTrue(server.batches.isEmpty())
    }

    @Test
    fun badRequestIsFailedNotRetried() {
        val server = FakeServer(onBatch = { _, _ -> ApiResult.Failed(400, "BATCH_TOO_LARGE") })
        val store = MemoryStore()
        val r = syncRun(FakeInbox(listOf(debit(1, now - 1000))), store).run(server, true, 0) {}
        assertEquals(RunOutcome.DONE, r.outcome)
        assertEquals(SyncPhase.FAILED, store.state.phase)
        assertEquals("BATCH_TOO_LARGE", store.state.lastError?.code)
    }

    @Test
    fun R_M022_1_aSecondRunWhileOneHoldsTheLockExitsQuietly() {
        val lock = RunLock()
        assertTrue(lock.tryAcquire())
        val store = MemoryStore()
        val server = FakeServer()
        val r = syncRun(FakeInbox(listOf(debit(1, now - 1000))), store, lock).run(server, true, 0) {}
        assertEquals(RunOutcome.SKIPPED, r.outcome)
        assertTrue(server.batches.isEmpty())
        assertTrue(store.saved.isEmpty())
        lock.release()
    }

    @Test
    fun R_M021_2_noTickedSenderUploadsNothing() {
        val server = FakeServer()
        val store = MemoryStore(SyncState(tickedSenders = emptySet()))
        syncRun(FakeInbox((1..5).map { debit(it, now - 1000L * it) }), store).run(server, true, 0) {}
        assertTrue(server.batches.isEmpty())
        // Since 2026-12-02 (R-M030-1) the run stops before reading instead of dropping each message as NOT_TICKED.
        assertEquals(SyncPhase.NEEDS_SETUP, store.state.phase)
    }

    @Test
    fun R_M021_4_aNewRulesVersionRereadsTheBackfill() {
        val inbox = FakeInbox(emptyList())
        val store = MemoryStore(SyncState(tickedSenders = setOf("AXISBK"), scannedThroughMs = now - 86_400_000L, rulesVersionAtLastSuccess = rules.version - 1))
        syncRun(inbox, store).run(FakeServer(), true, 0) {}
        assertEquals(now - 31 * 86_400_000L, inbox.reads.single())
        assertEquals(rules.version, store.state.rulesVersionAtLastSuccess)
    }

    @Test
    fun R_M022_6_rejectedListKeepsTheLast50() {
        val msgs = (1..60).map { debit(it, now - 3_600_000L + it * 1000L) }
        val server = FakeServer(onBatch = { _, b -> ApiResult.Ok(IngestResult(emptyList(), emptyList(), b.map { Rejection(it.id, "INVALID_MESSAGE") }, null)) })
        val store = MemoryStore()
        syncRun(FakeInbox(msgs), store).run(server, true, 0) {}
        assertEquals(50, store.state.rejected.size)
        assertEquals(msgs.last().id, store.state.rejected.last().id)
    }

    @Test
    fun R_M022_7_logsHoldCountsAndCodesButNoBodiesSendersOrTokens() {
        val lines = mutableListOf<String>()
        val msgs = listOf(debit(1, now - 2000), otp(1, now - 1000))
        syncRun(FakeInbox(msgs), MemoryStore(), log = { lines += it }).run(FakeServer(), true, 0) {}
        val all = lines.joinToString("\n")
        assertTrue(all.contains("event=sync_run_end state=IDLE"), all)
        assertTrue(all.contains("dropped=OTP:1"), all)
        for (secret in listOf("debited", "OTP for", "AX-AXISBK-S", "AXISBK", "hdt_")) assertFalse(all.contains(secret), "log leaked '$secret'")
    }

    @Test
    fun R_M022_9_everyStateChangeIsSaved() {
        val store = MemoryStore()
        syncRun(FakeInbox(listOf(debit(1, now - 1000))), store).run(FakeServer(), true, 0) {}
        // start, after the one batch (progress, SPEC-M030 step 7), end
        assertEquals(listOf(SyncPhase.RUNNING, SyncPhase.RUNNING, SyncPhase.IDLE), store.saved.map { it.phase })
    }

    @Test
    fun invalidServerCronFallsBackTo22hIstAndIsReported() {
        val server = FakeServer(configResult = { ApiResult.Ok(DeviceConfig(listOf("*"), "bad", "Asia/Kolkata", 31, null)) })
        val store = MemoryStore()
        val r = syncRun(FakeInbox(emptyList()), store).run(server, true, 0) {}
        assertEquals(at("2026-11-18T22:00:00"), r.nextRunAtMs)
        assertEquals(SyncPhase.IDLE, store.state.phase)
        assertEquals("INVALID_CRON", store.state.lastError?.code)
    }

    // ---- SPEC-M030 (decisions 2026-12-02)

    @Test
    fun R_M030_1_aRunWithNoTickedSendersNeedsSetupReadsNothingAndKeepsTheWindow() {
        val inbox = FakeInbox(listOf(debit(1, now - 1000)))
        val server = FakeServer()
        val store = MemoryStore(SyncState(tickedSenders = emptySet()))
        syncRun(inbox, store).run(server, true, 0) {}

        assertEquals(SyncPhase.NEEDS_SETUP, store.state.phase)
        assertEquals("NO_SENDERS_TICKED", store.state.lastError?.code)
        assertTrue(inbox.reads.isEmpty(), "the inbox must not be read")
        assertTrue(server.batches.isEmpty())
        assertNull(store.state.scannedThroughMs, "a later backfill must still read the whole window")
        assertNull(store.state.lastSuccessAtMs)
    }

    @Test
    fun R_M030_2_tickingANewSenderRereadsTheBackfillWindowOnce() {
        val day = 86_400_000L
        val inbox = FakeInbox(listOf(debit(1, now - 20 * day)))
        val store = MemoryStore(SyncState(
            tickedSenders = setOf("AXISBK", "SBIINB"), tickedAtLastSuccess = setOf("AXISBK"),
            scannedThroughMs = now - day, rulesVersionAtLastSuccess = rules.version,
        ))
        syncRun(inbox, store).run(FakeServer(), true, 0) {}
        assertEquals(listOf(now - 31 * day), inbox.reads)
        assertEquals(setOf("AXISBK", "SBIINB"), store.state.tickedAtLastSuccess)

        syncRun(inbox, store).run(FakeServer(), true, 0) {}
        assertEquals(now - day - ReadWindow.OVERLAP_MS, inbox.reads[1], "the second run reads the normal window again")
    }

    @Test
    fun R_M030_2_untickingASenderKeepsTheNormalWindow() {
        val day = 86_400_000L
        val inbox = FakeInbox(emptyList())
        val store = MemoryStore(SyncState(
            tickedSenders = setOf("AXISBK"), tickedAtLastSuccess = setOf("AXISBK", "SBIINB"),
            scannedThroughMs = now - day, rulesVersionAtLastSuccess = rules.version,
        ))
        syncRun(inbox, store).run(FakeServer(), true, 0) {}
        assertEquals(listOf(now - day - ReadWindow.OVERLAP_MS), inbox.reads)
    }

    @Test
    fun AC_M030_progressIsSavedAfterEachBatch() {
        val msgs = (1..250).map { debit(it, now - 86_400_000L + it * 1000L) }
        val store = MemoryStore()
        syncRun(FakeInbox(msgs), store).run(FakeServer(), true, 0) {}
        val running = store.saved.filter { it.phase == SyncPhase.RUNNING }.mapNotNull { it.lastRun }
        assertEquals(listOf(1 to 100, 2 to 200, 3 to 250), running.map { it.batchesDone to it.uploaded })
        assertTrue(running.all { it.batches == 3 })
    }
}
