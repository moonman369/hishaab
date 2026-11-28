package `in`.moonman.hishaab.sync.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SyncStateCodecTest {
    @Test
    fun roundTripsEveryField() {
        val s = SyncState(
            phase = SyncPhase.FAILED,
            lastRunAtMs = 1, lastSuccessAtMs = 2, nextRunAtMs = 3,
            lastError = SyncError("HASH_MISMATCH", 4),
            lastRun = RunCounts(10, mapOf(DropReason.OTP to 3, DropReason.PROMO to 5), 2, 1, 1, 0, 1),
            scannedThroughMs = 5, rulesVersionAtLastSuccess = 1,
            tickedSenders = setOf("SBIINB", "AXISBK"),
            rejected = listOf(RejectedItem("abc", "AX-AXISBK-S", 6, "SENDER_NOT_ALLOWED")),
            scanCron = "0 0 22 * * *", scanZone = "Asia/Kolkata",
        )
        assertEquals(s, SyncStateCodec.decode(SyncStateCodec.encode(s)))
        assertEquals(SyncState(), SyncStateCodec.decode(SyncStateCodec.encode(SyncState())))
    }

    @Test
    fun brokenOrMissingInputGivesAFreshState() {
        assertEquals(SyncState(), SyncStateCodec.decode(null))
        assertEquals(SyncState(), SyncStateCodec.decode("{oops"))
        assertEquals(SyncState(), SyncStateCodec.decode("""{"phase":"SOMETHING_NEW"}"""))
    }

    @Test
    fun toStringNeverListsSenders() {
        assertEquals(false, SyncState(tickedSenders = setOf("AXISBK")).toString().contains("AXISBK"))
    }
}
