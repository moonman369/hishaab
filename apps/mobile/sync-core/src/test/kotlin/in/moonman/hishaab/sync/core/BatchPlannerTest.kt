package `in`.moonman.hishaab.sync.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.random.Random

/** R-M020-5. */
class BatchPlannerTest {
    private fun sms(i: Int, t: Long) = InboxSms(sender = "AX-AXISBK-S", body = "synthetic $i", receivedAtMs = t)

    @Test
    fun AC_M020_7_250MessagesInRandomOrderGive3AscendingBatches() {
        val msgs = (0 until 250).map { sms(it, 1_700_000_000_000L + it * 1000L) }.shuffled(Random(42))
        val batches = BatchPlanner.batches(msgs)
        assertEquals(listOf(100, 100, 50), batches.map { it.size })
        val flat = batches.flatten().map { it.receivedAtMs }
        assertEquals(flat.sorted(), flat)
        assertEquals(250, flat.toSet().size)
    }

    @Test
    fun tiesAreOrderedById() {
        val a = sms(1, 5L)
        val b = sms(2, 5L)
        val expected = listOf(a, b).sortedBy { SmsId.of(it.sender, it.body, it.receivedAtMs) }
        assertEquals(expected, BatchPlanner.batches(listOf(b, a)).single())
        assertEquals(expected, BatchPlanner.batches(listOf(a, b)).single())
    }

    @Test
    fun emptyInputGivesNoBatches() {
        assertTrue(BatchPlanner.batches(emptyList()).isEmpty())
    }

    @Test
    fun sizeMustFitTheServerLimit() {
        assertThrows<IllegalArgumentException> { BatchPlanner.batches(listOf(sms(1, 1)), size = 0) }
        assertThrows<IllegalArgumentException> { BatchPlanner.batches(listOf(sms(1, 1)), size = 501) }
        assertEquals(1, BatchPlanner.batches(listOf(sms(1, 1)), size = 500).size)
    }
}
