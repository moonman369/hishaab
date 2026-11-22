package in.moonman.hishaab.invest.internal;

import static org.assertj.core.api.Assertions.assertThat;

import in.moonman.hishaab.invest.internal.InstalmentMatcher.Candidate;
import in.moonman.hishaab.invest.internal.InstalmentMatcher.Evidence;
import in.moonman.hishaab.invest.internal.InstalmentMatcher.EvidenceKind;
import in.moonman.hishaab.invest.internal.InstalmentMatcher.Rules;
import java.time.LocalDate;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** SPEC-046 R-046-2..8, the pure decision rules. Synthetic folios and names only (HLD D-25). */
class InstalmentMatcherTest {

    private static final Rules RULES = new Rules(2, 5, 10_000); // 1%
    private static final LocalDate DUE = LocalDate.of(2026, 11, 5);
    private static final UUID SBI = UUID.randomUUID();
    private static final List<String> HINTS =
            List.of("SIP", "NACH", "ACH", "MUTUAL FUND", "FOLIO", "BSE STAR", "CAMS", "KFIN", "ICCL");

    private static Candidate sip(long paise, UUID account, List<String> matchText, Set<EvidenceKind> existing) {
        return new Candidate(UUID.randomUUID(), UUID.randomUUID(), "SIP", DUE, paise, account, matchText, existing);
    }

    private static Candidate sip(long paise) {
        return sip(paise, null, List.of(), EnumSet.noneOf(EvidenceKind.class));
    }

    private static Evidence debit(long paise, LocalDate date, UUID account, String text) {
        return new Evidence(EvidenceKind.BANK_DEBIT, paise, date, account, text);
    }

    private static Evidence allotment(long paise, String text) {
        return new Evidence(EvidenceKind.AMC_CONFIRMATION, paise, DUE, null, text);
    }

    @Test
    void AC_046_01_exactDebitOnTheSameAccountIsTheOneCandidate() {
        Candidate c = sip(100_000, SBI, List.of(), EnumSet.noneOf(EvidenceKind.class));

        assertThat(InstalmentMatcher.candidates(debit(100_000, DUE, SBI, "trf to ICCL"), List.of(c), RULES))
                .containsExactly(c);
        assertThat(InstalmentMatcher.candidates(debit(100_000, DUE, UUID.randomUUID(), "x"), List.of(c), RULES))
                .as("R-046-4 another account").isEmpty();
        assertThat(InstalmentMatcher.candidates(debit(100_100, DUE, SBI, "x"), List.of(c), RULES))
                .as("R-046-3 debits are exact").isEmpty();
    }

    @Test
    void R_046_02_windowIsTwoDaysBeforeToFiveDaysAfterTheDueDate() {
        assertThat(InstalmentMatcher.inWindow(DUE.minusDays(2), DUE, RULES)).isTrue();
        assertThat(InstalmentMatcher.inWindow(DUE.minusDays(3), DUE, RULES)).isFalse();
        assertThat(InstalmentMatcher.inWindow(DUE.plusDays(5), DUE, RULES)).isTrue();
        assertThat(InstalmentMatcher.inWindow(DUE.plusDays(6), DUE, RULES)).isFalse();
    }

    @Test
    void AC_046_02_allotmentMayBeShortByStampDutyButNeverOver() {
        assertThat(InstalmentMatcher.amountMatches(EvidenceKind.AMC_CONFIRMATION, 100_000, 99_995, 100)).isTrue();
        assertThat(InstalmentMatcher.amountMatches(EvidenceKind.AMC_CONFIRMATION, 100_000, 99_990, 100)).isTrue();
        assertThat(InstalmentMatcher.amountMatches(EvidenceKind.AMC_CONFIRMATION, 100_000, 100_000, 100)).isTrue();
        assertThat(InstalmentMatcher.amountMatches(EvidenceKind.AMC_CONFIRMATION, 100_000, 100_001, 100)).isFalse();
        // tiny instalments still allow 1 paisa
        assertThat(InstalmentMatcher.amountMatches(EvidenceKind.AMC_CONFIRMATION, 500, 499, 100)).isTrue();
    }

    @Test
    void AC_046_09_allotmentOutsideToleranceIsNotAMatch() {
        assertThat(InstalmentMatcher.amountMatches(EvidenceKind.AMC_CONFIRMATION, 100_000, 99_000, 10_000)).isTrue();
        assertThat(InstalmentMatcher.amountMatches(EvidenceKind.AMC_CONFIRMATION, 100_000, 98_999, 10_000)).isFalse();
        assertThat(InstalmentMatcher.candidates(allotment(98_900, "folio 7000123/38"), List.of(sip(100_000)), RULES))
                .isEmpty();
    }

    @Test
    void AC_046_04_twoSameSipsWithoutMatchTextAreBothCandidates() {
        Candidate a = sip(100_000);
        Candidate b = sip(100_000);

        assertThat(InstalmentMatcher.candidates(debit(100_000, DUE, SBI, "trf to ICCL"), List.of(a, b), RULES))
                .containsExactly(a, b);
    }

    @Test
    void AC_046_05_foliosInMatchTextSeparateTwoSameSips() {
        Candidate a = sip(100_000, null, List.of("7000123/38"), EnumSet.noneOf(EvidenceKind.class));
        Candidate b = sip(100_000, null, List.of("Folio 7000456"), EnumSet.noneOf(EvidenceKind.class));

        assertThat(InstalmentMatcher.candidates(allotment(99_995,
                "Your Purchase of Rs.999.95 for folio 7000123/38 in Beta Fund is processed"), List.of(a, b), RULES))
                .containsExactly(a);
        assertThat(InstalmentMatcher.candidates(allotment(99_995,
                "Your Purchase of Rs.999.95 for FOLIO  7000456 / 11 in Gamma Fund is processed"), List.of(a, b), RULES))
                .containsExactly(b);
    }

    @Test
    void R_046_05_textEntriesAreCaseInsensitiveWithCollapsedWhitespace() {
        assertThat(InstalmentMatcher.textMatches(List.of("beta  small cap"), "Units of BETA SMALL\nCAP allotted")).isTrue();
        assertThat(InstalmentMatcher.textMatches(List.of("gamma"), "Units of BETA allotted")).isFalse();
        assertThat(InstalmentMatcher.textMatches(List.of(), "anything")).isTrue();
        assertThat(InstalmentMatcher.textMatches(List.of("7000123"), "ref 17000999")).isFalse();
    }

    @Test
    void R_046_09_eachKindProvesAnInstalmentOnceAndFailuresSkipPaidOnes() {
        Set<EvidenceKind> byAllotment = EnumSet.of(EvidenceKind.AMC_CONFIRMATION);

        assertThat(InstalmentMatcher.stillOpenFor(EvidenceKind.BANK_DEBIT, byAllotment)).isTrue(); // AC-046-3
        assertThat(InstalmentMatcher.stillOpenFor(EvidenceKind.AMC_CONFIRMATION, byAllotment)).isFalse();
        assertThat(InstalmentMatcher.stillOpenFor(EvidenceKind.FAILED_DEBIT, byAllotment)).isFalse();
        assertThat(InstalmentMatcher.stillOpenFor(EvidenceKind.BANK_DEBIT, EnumSet.of(EvidenceKind.FAILED_DEBIT)))
                .as("AC-046-7 a retry after a failure").isTrue();
    }

    @Test
    void R_046_07_investmentHintsAreWholeWords() {
        assertThat(InstalmentMatcher.looksLikeInvestment("trf to ICCL MUTUAL FUND", HINTS)).isTrue();
        assertThat(InstalmentMatcher.looksLikeInvestment("NACH debit for mutual\nfund", HINTS)).isTrue();
        assertThat(InstalmentMatcher.looksLikeInvestment("trf to ACHIEVERS GYM", HINTS)).isFalse();
        assertThat(InstalmentMatcher.looksLikeInvestment("trf to Gossip Cafe", HINTS)).isFalse();
    }

    @Test
    void R_046_01_failedDebitNeedsExactlyOneAmount() {
        assertThat(InstalmentMatcher.singleAmount("Your SIP debit of Rs.2,500.00 via NACH failed")).contains(250_000L);
        assertThat(InstalmentMatcher.singleAmount("Rs 2500 failed. Rs.2500.00 not debited")).contains(250_000L);
        assertThat(InstalmentMatcher.singleAmount("Rs.2500 failed, charges INR 590")).isEqualTo(Optional.empty());
        assertThat(InstalmentMatcher.singleAmount("Your SIP debit failed")).isEmpty();
    }
}
