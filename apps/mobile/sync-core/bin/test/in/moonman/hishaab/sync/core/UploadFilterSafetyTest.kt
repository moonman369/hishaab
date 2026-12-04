package `in`.moonman.hishaab.sync.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** SPEC-M021 AC-2..10 and the rules R-M021-1..3. Bodies are synthetic. */
class UploadFilterSafetyTest {
    private val rules = FilterRules.load()
    private val ticked = setOf("AXISBK", "SBIINB")
    private val filter = UploadFilter(rules, ticked, listOf("*"))
    private fun sms(body: String, sender: String = "AX-AXISBK-S") = InboxSms(sender, body, 1_763_400_000_000L)

    @Test
    fun AC_M021_02_otpForATxnWithoutCompletedActionIsDropped() {
        val r = filter.decide(sms("482913 is your OTP for txn of Rs 500.00 at AMAZON. Do not share."))
        assertEquals(FilterResult(Decision.DROP, DropReason.OTP, "OTP:otp-with-code", "OTP"), r)
    }

    @Test
    fun AC_M021_03_debitWithOtpFooterIsUploaded() {
        val r = filter.decide(sms("INR 450.00 debited from A/c no. XX0000 on 17-11-26 for UPI/P2M/600000000001/SWIGGY. Never share your OTP"))
        assertEquals(Decision.UPLOAD, r.decision)
        assertNull(r.reason)
    }

    @Test
    fun AC_M021_04_mandateReminderIsUploaded() {
        assertEquals(Decision.UPLOAD, filter.decide(sms("Rs 499 will be debited on 20-11 for your mandate")).decision)
    }

    @Test
    fun AC_M021_05_untickedAndNonHeaderSenders() {
        val only = UploadFilter(rules, setOf("AXISBK"), listOf("*"))
        val debit = "INR 100.00 debited from A/c XX0000 on 17-11-26"
        assertEquals(DropReason.NOT_TICKED, only.decide(sms(debit, "JD-SBIINB")).reason)
        assertEquals(DropReason.NOT_A_SENDER_ID, only.decide(sms(debit, "+919876543210")).reason)
    }

    @Test
    fun AC_M021_06_emptyTickedSetDropsEveryVector() {
        val none = UploadFilter(rules, emptySet(), listOf("*"))
        val uploaded = FilterVectors.all.filter { none.decide(it.sms).decision == Decision.UPLOAD }
        assertEquals(emptyList<FilterVectors.Vector>(), uploaded)
    }

    @Test
    fun AC_M021_07_serverAllowlistIsRespected() {
        val f = UploadFilter(rules, setOf("AXISBK", "SBIINB"), listOf("AXISBK"))
        assertEquals(DropReason.NOT_ON_SERVER_ALLOWLIST, f.decide(sms("INR 100.00 debited from A/c XX0000", "JD-SBIINB")).reason)
        assertEquals(Decision.UPLOAD, f.decide(sms("INR 100.00 debited from A/c XX0000", "AX-AXISBK-S")).decision)
    }

    @Test
    fun AC_M021_08_promoDroppedUnlessItReportsACredit() {
        assertEquals(DropReason.PROMO, filter.decide(sms("Get 10% cashback on your card. Shop now!")).reason)
        assertEquals(Decision.UPLOAD, filter.decide(sms("Congrats! Rs 250 cashback credited to A/c XX1234")).decision)
    }

    @Test
    fun AC_M021_09_noticeWithoutAmountIsNoMoney() {
        assertEquals(DropReason.NO_MONEY, filter.decide(sms("Your account statement for Oct is ready")).reason)
    }

    @Test
    fun AC_M021_10_crlfBodyIsDecidedOnACopyAndUploadedUntouched() {
        val body = "INR 320.00 DEBITED from A/c XX0000\r\non 17-11-26  for UPI/P2M/600000000002/SHOP. "
        val original = sms(body)
        assertEquals(Decision.UPLOAD, filter.decide(original).decision)
        assertEquals(body, original.body)
        assertEquals(SmsId.of("AX-AXISBK-S", body, 1_763_400_000_000L), original.id)
    }

    @Test
    fun F4_tooLongOrNulOrBadDateIsInvalid() {
        assertEquals(DropReason.INVALID, filter.decide(sms("INR 1.00 debited " + "x".repeat(10_000))).reason)
        assertEquals(DropReason.INVALID, filter.decide(sms("INR 1.00 debited\u0000")).reason)
        assertEquals(DropReason.INVALID, filter.decide(InboxSms("AX-AXISBK-S", "INR 1.00 debited", 0L)).reason)
        assertEquals(Decision.UPLOAD, filter.decide(sms("INR 1.00 debited " + "x".repeat(10_000 - 17))).decision)
    }

    @Test
    fun phoneOnlyWordingNeverDropsWhatTheBackendWouldCount() {
        // Phone-only OTP wording plus a failure → backend FAILED_TXN → must upload.
        assertEquals(Decision.UPLOAD, filter.decide(sms("Your login code 4821 attempt failed. Txn not completed.")).decision)
        // Phone-only promo wording on an allotment → backend INVESTMENT_CONFIRMATION → must upload.
        assertEquals(Decision.UPLOAD, filter.decide(sms("Shop now! Folio 7700000000: 10.5 units allotted at NAV 20.10", "AX-AXISBK-S")).decision)
        // A failed payment without an amount is not "no money".
        assertEquals(Decision.UPLOAD, filter.decide(sms("Your UPI payment was declined.")).decision)
    }

    @Test
    fun R_M021_01_decisionIsPureAndRepeatable() {
        val m = sms("INR 450.00 debited from A/c XX0000")
        assertEquals(filter.decide(m), UploadFilter(FilterRules.load(), ticked, listOf("*")).decide(m))
    }

    @Test
    fun R_M021_04_rulesCarryAVersionAndSource() {
        assertEquals(1, rules.version)
        assertEquals(true, rules.derivedFrom.startsWith("classify/common.yml @ "))
    }
}
