package `in`.moonman.hishaab.sync.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.time.LocalDateTime
import java.time.ZoneId

/** R-M020-3 / R-M020-4. */
class ReadWindowTest {
    private val ist = ZoneId.of("Asia/Kolkata")
    private fun at(s: String) = LocalDateTime.parse(s).atZone(ist).toInstant().toEpochMilli()
    private val day = 86_400_000L
    private val now = at("2026-11-13T10:00:00")

    @Test
    fun AC_M020_4_firstRunReadsTheWholeBackfill() {
        assertEquals(now - 31 * day, ReadWindow.start(now, serverCursorMs = null, scannedThroughMs = null, backfillDays = 31, rulesChangedSinceLastRun = false))
    }

    @Test
    fun AC_M020_5_laterRunStartsFromTheNewestKnownPointMinus48h() {
        val start = ReadWindow.start(now, serverCursorMs = at("2026-11-10T20:00:00"), scannedThroughMs = at("2026-11-12T22:00:00"), backfillDays = 31, rulesChangedSinceLastRun = false)
        assertEquals(at("2026-11-10T22:00:00"), start)
    }

    @Test
    fun AC_M020_6_rulesChangeRereadsTheBackfill() {
        val start = ReadWindow.start(now, serverCursorMs = at("2026-11-10T20:00:00"), scannedThroughMs = at("2026-11-12T22:00:00"), backfillDays = 31, rulesChangedSinceLastRun = true)
        assertEquals(now - 31 * day, start)
    }

    @Test
    fun serverCursorAloneIsEnough() {
        assertEquals(at("2026-11-08T20:00:00"), ReadWindow.start(now, at("2026-11-10T20:00:00"), null, 31, false))
    }

    @Test
    fun neverEarlierThanTheBackfillAfterTheFirstRun() {
        // Phone was off for 60 days: still only backfillDays are read.
        assertEquals(now - 31 * day, ReadWindow.start(now, now - 60 * day, null, 31, false))
    }

    @Test
    fun neverLaterThanNow() {
        // A clock that jumped back, or an SMS dated in the future, must not push the window past now.
        assertEquals(now, ReadWindow.start(now, now + 10 * day, now + 10 * day, 31, false))
    }

    @Test
    fun overlapIs48Hours() {
        assertEquals(48 * 3_600_000L, ReadWindow.OVERLAP_MS)
    }
}
