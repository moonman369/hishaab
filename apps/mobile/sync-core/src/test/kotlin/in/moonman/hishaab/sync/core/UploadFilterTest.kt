package `in`.moonman.hishaab.sync.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource

/** AC-M021-1: the phone's decision on every shared vector (SPEC §4.3). */
class UploadFilterTest {
    companion object {
        @JvmStatic
        fun vectors() = FilterVectors.all
    }

    private val filter = UploadFilter(FilterRules.load(), FilterVectors.tickedSenders, FilterVectors.serverAllowlist)

    @ParameterizedTest(name = "{0}")
    @MethodSource("vectors")
    fun AC_M021_01_everyVectorGivesItsDecisionAndReason(v: FilterVectors.Vector) {
        val r = filter.decide(v.sms)
        assertEquals(v.expectedDecision, r.decision, "decision (rule ${r.rule})")
        assertEquals(v.expectedReason, r.reason, "reason (rule ${r.rule})")
        if (r.decision == Decision.DROP) assertTrue(!r.rule.isNullOrBlank(), "R-M021-3: a drop names its rule")
    }

    /** The phone's copy of the backend rules gives the same class as the backend (the backend checks it too, B-1). */
    @ParameterizedTest(name = "{0}")
    @MethodSource("vectors")
    fun phoneCopyOfBackendRulesAgreesOnTheClass(v: FilterVectors.Vector) {
        assertEquals(v.backendClass, FilterRules.load().backendClassOf(v.body))
    }

    @Test
    fun R_M021_5_vectorsCoverTheRequiredShapes() {
        val names = FilterVectors.all.map { it.name }.toSet()
        val required = listOf(
            "pure_otp_code_first", "otp_with_amount_no_completed_action", "upi_debit_with_otp_warning_footer",
            "upi_debit_axis", "upi_credit_axis", "card_spend_sbi", "credit_card_bill_paid_sbi", "fund_house_sip_processed",
            "sip_reminder_due", "failed_debit_with_amount", "balance_only_axis", "promo_loan_offer", "promo_that_reports_a_credit",
            "bank_notice_no_amount", "personal_phone_number", "unticked_bank_sender", "body_with_nul", "crlf_line_endings_debit",
            "promo_hindi_mixed_script",
        )
        assertEquals(emptyList<String>(), required.filterNot { it in names })
        // At least 2 variants per UPLOAD class.
        val uploadsByClass = FilterVectors.all.filter { it.expectedDecision == Decision.UPLOAD }.groupingBy { it.backendClass }.eachCount()
        assertTrue(uploadsByClass.values.all { it >= 2 }, "UPLOAD variants per class: $uploadsByClass")
    }

    @Test
    fun R_M021_6_noContentDropIsSomethingTheBackendWouldCount() {
        val protectedClasses = setOf("TRANSACTION", "INVESTMENT_CONFIRMATION", "FAILED_TXN")
        val contentReasons = setOf(DropReason.OTP, DropReason.PROMO, DropReason.NO_MONEY)
        val offenders = FilterVectors.all.filter { it.expectedReason in contentReasons && it.backendClass in protectedClasses }
        assertEquals(emptyList<FilterVectors.Vector>(), offenders)
    }
}
