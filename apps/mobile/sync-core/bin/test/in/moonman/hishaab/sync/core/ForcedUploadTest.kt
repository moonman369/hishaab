package `in`.moonman.hishaab.sync.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Q-M6 "Upload this one anyway" (answered yes, 2026-12-02). Allowed only for a message evaluated in a fully
 * successful run (phase IDLE, date ≤ scannedThroughMs), so the server cursor can never jump past a message
 * that was not uploaded (H-10). Never for drops the server would reject.
 */
class ForcedUploadTest {
    private val rules = FilterRules.load()
    private val now = 1_764_000_000_000L
    private val otp = InboxSms("AX-AXISBK-S", "482913 is your OTP for login. Do not share.", now - 2000)
    private val debit = InboxSms("AX-AXISBK-S", "INR 450.00 debited from A/c XX0000", now - 2500)
    private val idle = SyncState(phase = SyncPhase.IDLE, scannedThroughMs = now - 1000, tickedSenders = setOf("AXISBK"))

    private class Store(var state: SyncState) : SyncStateStore {
        override fun load() = state
        override fun save(state: SyncState) {
            this.state = state
        }
    }

    private class Api(val answer: (List<InboxSms>) -> ApiResult<IngestResult>) : DeviceApi {
        val sent = mutableListOf<List<InboxSms>>()
        override fun config(): ApiResult<DeviceConfig> = error("not used")
        override fun ingest(batch: List<InboxSms>): ApiResult<IngestResult> = answer(batch).also { sent += batch }
        override fun updateFcmToken(token: String): ApiResult<Unit> = error("not used")
    }

    private fun accepted() = Api { b -> ApiResult.Ok(IngestResult(b.map { it.id }, emptyList(), emptyList(), null)) }

    private fun upload(id: String, store: Store, api: DeviceApi?, inbox: List<InboxSms> = listOf(otp, debit), lock: RunLock = RunLock()) =
        ForcedUpload.upload(id, inbox, rules, api, store, lock, clock = { now })

    @Test
    fun aDroppedMessageIsUploadedAloneAndRecorded() {
        val store = Store(idle)
        val api = accepted()
        assertEquals(ForcedUpload.Result.Uploaded(duplicate = false), upload(otp.id, store, api))
        assertEquals(listOf(listOf(otp)), api.sent, "only that message, body untouched")
        val rec = store.state.forcedUploads.single()
        assertEquals(ForcedUploadRecord(otp.id, otp.sender, otp.receivedAtMs, DropReason.OTP, now), rec)
    }

    @Test
    fun theServerAlreadyHavingItIsReportedAsDuplicate() {
        val store = Store(idle)
        val api = Api { b -> ApiResult.Ok(IngestResult(emptyList(), b.map { it.id }, emptyList(), null)) }
        assertEquals(ForcedUpload.Result.Uploaded(duplicate = true), upload(otp.id, store, api))
    }

    @Test
    fun H_10_notAllowedBeforeASuccessfulRunHasCoveredTheMessage() {
        assertEquals(ForcedUpload.Result.Failed("NOT_YET_SYNCED"), upload(otp.id, Store(idle.copy(scannedThroughMs = now - 3000)), accepted()))
        assertEquals(ForcedUpload.Result.Failed("SYNC_NOT_IDLE"), upload(otp.id, Store(idle.copy(phase = SyncPhase.RETRYING)), accepted()))
        assertEquals(ForcedUpload.Result.Failed("NOT_YET_SYNCED"), upload(otp.id, Store(idle.copy(scannedThroughMs = null)), accepted()))
    }

    @Test
    fun notAllowedForDropsTheServerWouldReject() {
        val nul = InboxSms("AX-AXISBK-S", "INR 1.00 debited\u0000", now - 3000)
        val api = accepted()
        assertEquals(ForcedUpload.Result.Failed("SERVER_WOULD_REJECT"), upload(nul.id, Store(idle), api, listOf(nul)))
        assertTrue(api.sent.isEmpty())
    }

    @Test
    fun aMessageTheFilterUploadsIsNotForced() {
        assertEquals(ForcedUpload.Result.Failed("NOT_DROPPED"), upload(debit.id, Store(idle), accepted()))
    }

    @Test
    fun unknownIdNoDeviceAndBusyAreReported() {
        assertEquals(ForcedUpload.Result.Failed("NOT_FOUND"), upload("nope", Store(idle), accepted()))
        assertEquals(ForcedUpload.Result.Failed("NOT_CONFIGURED"), upload(otp.id, Store(idle), null))
        val lock = RunLock().also { it.tryAcquire() }
        assertEquals(ForcedUpload.Result.Failed("SYNC_RUNNING"), upload(otp.id, Store(idle), accepted(), lock = lock))
    }

    @Test
    fun serverAnswersAreReportedByCodeAndNothingIsRecorded() {
        val store = Store(idle)
        val rejected = Api { b -> ApiResult.Ok(IngestResult(emptyList(), emptyList(), listOf(Rejection(b.single().id, "SENDER_NOT_ALLOWED")), null)) }
        assertEquals(ForcedUpload.Result.Failed("SENDER_NOT_ALLOWED"), upload(otp.id, store, rejected))
        assertEquals(ForcedUpload.Result.Failed("TIMEOUT"), upload(otp.id, store, Api { ApiResult.Retryable("TIMEOUT") }))
        assertEquals(ForcedUpload.Result.Failed("DEVICE_REVOKED"), upload(otp.id, store, Api { ApiResult.Unauthorized }))
        assertTrue(store.state.forcedUploads.isEmpty())
    }

    @Test
    fun blockerMatchesTheDroppedList() {
        assertNull(ForcedUpload.blocker(DropReason.OTP, now - 2000, idle))
        assertNull(ForcedUpload.blocker(DropReason.NOT_A_SENDER_ID, now - 2000, idle))
        assertEquals("SERVER_WOULD_REJECT", ForcedUpload.blocker(DropReason.NOT_ON_SERVER_ALLOWLIST, now - 2000, idle))
    }
}
