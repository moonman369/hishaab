package `in`.moonman.hishaab.sync.core

import com.cronutils.model.CronType
import com.cronutils.model.definition.CronDefinitionBuilder
import com.cronutils.model.time.ExecutionTime
import com.cronutils.parser.CronParser
import java.time.DateTimeException
import java.time.Instant
import java.time.ZoneId

/**
 * The next daily run from the server's `scanCron` / `scanZone` (R-M020-6). The cron is Spring's
 * 6-field form (`sec min hour dom mon dow`, e.g. `0 0 22 * * *`), parsed with cron-utils' Spring
 * definition and evaluated in `scanZone`. The result is strictly after `now`.
 */
object NextRun {
    const val FALLBACK_CRON: String = "0 0 22 * * *"
    const val FALLBACK_ZONE: String = "Asia/Kolkata"

    sealed interface Result {
        data class At(val atMs: Long) : Result
        data class Invalid(val code: String) : Result
    }

    /** What the scheduler uses: a time always, plus the error code to report when it had to fall back. */
    data class Planned(val atMs: Long, val errorCode: String?)

    private val parser = CronParser(CronDefinitionBuilder.instanceDefinitionFor(CronType.SPRING53))

    fun after(nowMs: Long, springCron: String, zone: String): Result {
        val zoneId = try {
            ZoneId.of(zone)
        } catch (e: DateTimeException) {
            return Result.Invalid("INVALID_ZONE")
        }
        val cron = try {
            parser.parse(springCron).validate()
        } catch (e: IllegalArgumentException) {
            return Result.Invalid("INVALID_CRON")
        }
        val next = ExecutionTime.forCron(cron).nextExecution(Instant.ofEpochMilli(nowMs).atZone(zoneId))
        return if (next.isPresent) Result.At(next.get().toInstant().toEpochMilli()) else Result.Invalid("INVALID_CRON")
    }

    /** `after`, or 22:00 Asia/Kolkata with the error code when the server's schedule is unusable. */
    fun afterOrFallback(nowMs: Long, springCron: String, zone: String): Planned =
        when (val r = after(nowMs, springCron, zone)) {
            is Result.At -> Planned(r.atMs, null)
            is Result.Invalid -> {
                val fallback = after(nowMs, FALLBACK_CRON, FALLBACK_ZONE) as Result.At
                Planned(fallback.atMs, r.code)
            }
        }
}
