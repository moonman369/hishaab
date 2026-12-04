package `in`.moonman.hishaab.sync.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.time.LocalDateTime
import java.time.ZoneId

/** R-M020-6: Spring 6-field cron, evaluated in scanZone, strictly after now. */
class NextRunTest {
    private val ist = ZoneId.of("Asia/Kolkata")
    private fun at(s: String) = LocalDateTime.parse(s).atZone(ist).toInstant().toEpochMilli()

    @Test
    fun AC_M020_8_beforeTheTimeGivesTheSameDay() {
        assertEquals(NextRun.Result.At(at("2026-11-17T22:00:00")), NextRun.after(at("2026-11-17T21:59:00"), "0 0 22 * * *", "Asia/Kolkata"))
    }

    @Test
    fun AC_M020_8_exactlyAtTheTimeGivesTheNextDay() {
        assertEquals(NextRun.Result.At(at("2026-11-18T22:00:00")), NextRun.after(at("2026-11-17T22:00:00"), "0 0 22 * * *", "Asia/Kolkata"))
    }

    @Test
    fun AC_M020_8_badCronIsInvalidCron() {
        assertEquals(NextRun.Result.Invalid("INVALID_CRON"), NextRun.after(at("2026-11-17T21:59:00"), "bad", "Asia/Kolkata"))
    }

    @Test
    fun fiveFieldUnixCronIsRejected() {
        // The backend stores Spring 6-field crons; a 5-field one means something is wrong upstream.
        assertEquals(NextRun.Result.Invalid("INVALID_CRON"), NextRun.after(at("2026-11-17T21:59:00"), "0 22 * * *", "Asia/Kolkata"))
    }

    @Test
    fun badZoneIsInvalidZone() {
        assertEquals(NextRun.Result.Invalid("INVALID_ZONE"), NextRun.after(at("2026-11-17T21:59:00"), "0 0 22 * * *", "Mars/Olympus"))
    }

    @Test
    fun theZoneDecidesTheWallClock() {
        // 22:00 in UTC is 03:30 IST the next morning.
        assertEquals(NextRun.Result.At(at("2026-11-18T03:30:00")), NextRun.after(at("2026-11-17T21:59:00"), "0 0 22 * * *", "UTC"))
    }

    @Test
    fun minuteSchedulesFromSettingsWork() {
        // AC-M057-1 writes "0 30 21 * * *".
        assertEquals(NextRun.Result.At(at("2026-11-17T21:30:00")), NextRun.after(at("2026-11-17T10:00:00"), "0 30 21 * * *", "Asia/Kolkata"))
    }

    @Test
    fun fallbackIs22hIst() {
        assertEquals(at("2026-11-17T22:00:00"), NextRun.afterOrFallback(at("2026-11-17T21:59:00"), "bad", "Asia/Kolkata").atMs)
        assertEquals("INVALID_CRON", NextRun.afterOrFallback(at("2026-11-17T21:59:00"), "bad", "Asia/Kolkata").errorCode)
        assertEquals(null, NextRun.afterOrFallback(at("2026-11-17T21:59:00"), "0 0 22 * * *", "Asia/Kolkata").errorCode)
    }
}
