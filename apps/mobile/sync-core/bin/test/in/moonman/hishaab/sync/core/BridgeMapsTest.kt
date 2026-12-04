package `in`.moonman.hishaab.sync.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

/** SPEC §4.7: the plain JSON-able objects the bridge hands to JS. */
class BridgeMapsTest {
    @Test
    fun statusHasTheSpecShape() {
        val s = SyncState(
            phase = SyncPhase.FAILED, lastRunAtMs = 1, lastSuccessAtMs = 2, nextRunAtMs = 3,
            lastError = SyncError("HASH_MISMATCH", 4),
            lastRun = RunCounts(10, mapOf(DropReason.OTP to 3), 7, 6, 1, 0, 1),
        )
        assertEquals(
            mapOf(
                "state" to "FAILED", "lastRunAtMs" to 1L, "lastSuccessAtMs" to 2L, "nextRunAtMs" to 3L,
                "lastError" to mapOf("code" to "HASH_MISMATCH", "at" to 4L),
                "lastRun" to mapOf(
                    "read" to 10, "dropped" to mapOf("OTP" to 3), "uploaded" to 7, "accepted" to 6,
                    "duplicate" to 1, "rejected" to 0, "batches" to 1, "batchesDone" to 0,
                ),
                "filterVersion" to 1,
            ),
            BridgeMaps.status(s, filterVersion = 1),
        )
    }

    @Test
    fun emptyStatusUsesNulls() {
        val m = BridgeMaps.status(SyncState(), 1)
        assertEquals("NEEDS_SETUP", m["state"])
        assertEquals(null, m["lastError"])
        assertEquals(null, m["lastRun"])
    }

    @Test
    fun rejectedItemsCarryNoBody() {
        val m = BridgeMaps.rejected(RejectedItem("id1", "AX-AXISBK-S", 5, "SENDER_NOT_ALLOWED"))
        assertEquals(mapOf("id" to "id1", "sender" to "AX-AXISBK-S", "receivedAtMs" to 5L, "reason" to "SENDER_NOT_ALLOWED"), m)
        assertFalse(m.containsKey("body"))
    }
}
