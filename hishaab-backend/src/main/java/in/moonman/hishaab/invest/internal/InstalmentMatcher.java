package in.moonman.hishaab.invest.internal;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * SPEC-046 decision rules, pure (no I/O): which instalments a piece of evidence could prove. The caller decides
 * what to do with 0, 1 or several candidates (R-046-6..8).
 */
final class InstalmentMatcher {

    enum EvidenceKind { BANK_DEBIT, AMC_CONFIRMATION, FAILED_DEBIT }

    /** One message or transaction. {@code accountId} null = unknown (fund-house and failed messages). */
    record Evidence(EvidenceKind kind, long amountPaise, LocalDate date, UUID accountId, String text) {
    }

    /** One instalment and what already proves it. */
    record Candidate(UUID instalmentId, UUID investmentId, String investmentName, LocalDate dueDate, long expectedPaise,
                     UUID accountId, List<String> matchText, Set<EvidenceKind> existing) {
    }

    /** Settings (SPEC-001 keys {@code investments.*}). */
    record Rules(int daysBefore, int daysAfter, int amcTolerancePpm) {
    }

    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final Pattern NON_DIGIT = Pattern.compile("\\D");
    /** Digit runs, allowing the separators folios and refs are printed with ("1234567/89", "12 345"). */
    private static final Pattern DIGIT_RUN = Pattern.compile("\\d(?:[\\s/.-]{0,2}\\d)*");
    private static final Pattern AMOUNT = Pattern.compile(
            "(?:rs\\.?|inr|₹)\\s*([0-9][0-9,]*(?:\\.[0-9]{1,2})?)", Pattern.CASE_INSENSITIVE);

    private InstalmentMatcher() {
    }

    /** R-046-2..5: every instalment in {@code pool} this evidence could prove. */
    static List<Candidate> candidates(Evidence e, List<Candidate> pool, Rules rules) {
        List<Candidate> result = new ArrayList<>();
        for (Candidate c : pool) {
            if (stillOpenFor(e.kind(), c.existing())
                    && inWindow(e.date(), c.dueDate(), rules)
                    && amountMatches(e.kind(), c.expectedPaise(), e.amountPaise(), rules.amcTolerancePpm())
                    && accountMatches(c.accountId(), e.accountId())
                    && textMatches(c.matchText(), e.text())) {
                result.add(c);
            }
        }
        return result;
    }

    /** A message proves an instalment once per kind; a failure never lands on an instalment already paid. */
    static boolean stillOpenFor(EvidenceKind kind, Set<EvidenceKind> existing) {
        return kind == EvidenceKind.FAILED_DEBIT ? existing.isEmpty() : !existing.contains(kind);
    }

    /** Message date within [due − before, due + after]. */
    static boolean inWindow(LocalDate date, LocalDate due, Rules rules) {
        return !date.isBefore(due.minusDays(rules.daysBefore())) && !date.isAfter(due.plusDays(rules.daysAfter()));
    }

    /** R-046-3: debits exact; fund-house allotments may be short by stamp duty, never over. */
    static boolean amountMatches(EvidenceKind kind, long expected, long amount, int tolerancePpm) {
        if (kind != EvidenceKind.AMC_CONFIRMATION) {
            return amount == expected;
        }
        long shortBy = expected - amount;
        long allowed = Math.max(1, new BigDecimal(expected).multiply(BigDecimal.valueOf(tolerancePpm))
                .divide(BigDecimal.valueOf(1_000_000), 0, java.math.RoundingMode.CEILING).longValueExact());
        return shortBy >= 0 && shortBy <= allowed;
    }

    /** R-046-4. */
    static boolean accountMatches(UUID investmentAccount, UUID evidenceAccount) {
        return investmentAccount == null || evidenceAccount == null || investmentAccount.equals(evidenceAccount);
    }

    /**
     * R-046-5: empty → true; otherwise at least one entry occurs in the text (case-insensitive, whitespace
     * collapsed). Entries with 4+ digits (folios, mandate refs) are compared on digits only.
     */
    static boolean textMatches(List<String> matchText, String text) {
        if (matchText == null || matchText.isEmpty()) {
            return true;
        }
        String haystack = normalise(text);
        List<String> runs = digitRuns(haystack);
        for (String entry : matchText) {
            String needle = normalise(entry);
            String digits = NON_DIGIT.matcher(needle).replaceAll("");
            if (digits.length() >= 4) {
                if (runs.stream().anyMatch(r -> r.contains(digits))) {
                    return true;
                }
            } else if (!needle.isEmpty() && haystack.contains(needle)) {
                return true;
            }
        }
        return false;
    }

    /** R-046-7: any hint as a whole word or phrase, case-insensitive. */
    static boolean looksLikeInvestment(String text, List<String> hints) {
        String haystack = normalise(text);
        for (String hint : hints) {
            String h = normalise(hint);
            if (h.isEmpty()) {
                continue;
            }
            Pattern p = Pattern.compile("(?<![a-z0-9])" + Pattern.quote(h).replace(" ", "\\E\\s+\\Q") + "(?![a-z0-9])");
            if (p.matcher(haystack).find()) {
                return true;
            }
        }
        return false;
    }

    /**
     * The one currency amount in a failed-debit message, in paise; empty when there is none or several different
     * ones (never guess, H-9).
     */
    static java.util.Optional<Long> singleAmount(String text) {
        Set<Long> amounts = new LinkedHashSet<>();
        Matcher m = AMOUNT.matcher(text == null ? "" : text);
        while (m.find()) {
            try {
                amounts.add(new BigDecimal(m.group(1).replace(",", "")).movePointRight(2).longValueExact());
            } catch (ArithmeticException | NumberFormatException e) {
                return java.util.Optional.empty();
            }
        }
        return amounts.size() == 1 ? java.util.Optional.of(amounts.iterator().next()) : java.util.Optional.empty();
    }

    private static String normalise(String s) {
        return WHITESPACE.matcher(Objects.requireNonNullElse(s, "").toLowerCase(Locale.ROOT)).replaceAll(" ").strip();
    }

    private static List<String> digitRuns(String s) {
        List<String> runs = new ArrayList<>();
        Matcher m = DIGIT_RUN.matcher(s);
        while (m.find()) {
            runs.add(NON_DIGIT.matcher(m.group()).replaceAll(""));
        }
        return runs;
    }
}
