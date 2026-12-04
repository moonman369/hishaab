package `in`.moonman.hishaab.sync.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** SPEC-M023 local lists (dropped, preview, senders) and R-M023-3 sample masking. Synthetic bodies. */
class LocalListsTest {
    private val rules = FilterRules.load()
    private val now = 1_764_000_000_000L
    private fun sms(sender: String, body: String, t: Long) = InboxSms(sender, body, t)

    @Test
    fun R_M023_3_sampleIsFirst60CharsWithDigitsAfterTheFirstTwoMasked() {
        assertEquals("INR 45•.•• debited from A/c XX•••• on ••-••-••", Samples.mask("INR 450.00 debited from A/c XX4821 on 17-11-26"))
        val long = "a".repeat(70)
        assertEquals("a".repeat(60) + "…", Samples.mask(long))
        assertEquals("line one line two", Samples.mask("line one\r\nline   two"))
        assertEquals("48••••", Samples.mask("482913"))
        assertEquals("", Samples.mask(""))
    }

    @Test
    fun maskingCountsCharactersNotBytes() {
        assertEquals("₹12,•••.•• credited", Samples.mask("₹12,345.67 credited"))
    }

    @Test
    fun sendersAreGroupedByMiddlePartWithCountsAndASuggestion() {
        val msgs = listOf(
            sms("AX-AXISBK-S", "INR 1.00 debited 111", now - 3000),
            sms("JD-AXISBK-T", "INR 2.00 debited 222", now - 1000),
            sms("VM-SBIINB-S", "Rs 3.00 credited", now - 2000),
            sms("AD-ALPHMF-S", "Units allotted", now - 500),
            sms("VM-SHOPZZ-P", "Sale now on", now - 100),
            sms("+919800000000", "hi", now),
        )
        val list = SenderSummaries.of(msgs)
        assertEquals(listOf("AXISBK", "ALPHMF", "SBIINB", "SHOPZZ"), list.map { it.middlePart }, "suggested first, then by count, then newest")
        val axis = list.first()
        assertEquals(listOf("AX-AXISBK-S", "JD-AXISBK-T"), axis.rawSenders)
        assertEquals(2, axis.count)
        assertEquals(now - 1000, axis.lastAtMs)
        assertEquals("INR 2.0• debited •••", axis.sample, "sample of the newest message, masked")
        assertTrue(axis.suggested)
        assertTrue(list.first { it.middlePart == "SBIINB" }.suggested)
        assertTrue(list.first { it.middlePart == "ALPHMF" }.suggested, "fund houses: names with MF")
        assertFalse(list.first { it.middlePart == "SHOPZZ" }.suggested)
    }

    @Test
    fun previewCountsEveryDecisionAndListsTheUploads() {
        val filter = UploadFilter(rules, setOf("AXISBK"), listOf("*"))
        val msgs = listOf(
            sms("AX-AXISBK-S", "INR 450.00 debited from A/c XX0000 on 17-11-26", now - 3000),
            sms("AX-AXISBK-S", "482913 is your OTP for login. Do not share.", now - 2000),
            sms("VM-SBIINB-S", "Rs 3.00 credited to A/c X0000", now - 1000),
            sms("+919800000000", "hello", now),
        )
        val p = UploadPreview.of(filter, msgs)
        assertEquals(1, p.uploadCount)
        assertEquals(mapOf(DropReason.OTP to 1, DropReason.NOT_TICKED to 1, DropReason.NOT_A_SENDER_ID to 1), p.dropped)
        assertEquals(listOf("AX-AXISBK-S"), p.uploads.map { it.sender })
        assertEquals("INR 45•.•• debited from A/c XX•••• on ••-••-••", p.uploads.single().sample)
    }

    @Test
    fun droppedListShowsReasonRuleAndWhetherItCanBeUploadedAnyway() {
        val filter = UploadFilter(rules, setOf("AXISBK"), listOf("*"))
        val state = SyncState(phase = SyncPhase.IDLE, scannedThroughMs = now - 1500)
        val otp = sms("AX-AXISBK-S", "482913 is your OTP for login. Do not share.", now - 2000)
        val newer = sms("AX-AXISBK-S", "Your account statement for Oct is ready", now - 1000)
        val nul = sms("AX-AXISBK-S", "INR 1.00 debited\u0000", now - 3000)
        val upload = sms("AX-AXISBK-S", "INR 450.00 debited from A/c XX0000", now - 2500)

        val list = DroppedList.of(filter, listOf(upload, otp, newer, nul), state)
        assertEquals(listOf(newer.id, otp.id, nul.id), list.map { it.id }, "newest first, uploads not listed")
        val o = list.first { it.id == otp.id }
        assertEquals(DropReason.OTP, o.reason)
        assertEquals("OTP:otp-with-code", o.rule)
        assertEquals("48•••• is your OTP for login. Do not share.", o.sample)
        assertNull(o.uploadAnywayBlocker)
        assertEquals("NOT_YET_SYNCED", list.first { it.id == newer.id }.uploadAnywayBlocker)
        assertEquals("SERVER_WOULD_REJECT", list.first { it.id == nul.id }.uploadAnywayBlocker)
    }
}
