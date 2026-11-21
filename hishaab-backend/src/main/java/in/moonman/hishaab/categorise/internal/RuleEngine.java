package in.moonman.hishaab.categorise.internal;

import in.moonman.hishaab.categorise.CategoryService.MatchType;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/** SPEC-043 R-043-3, pure: which rule decides a transaction's category. */
final class RuleEngine {

    record Rule(UUID id, MatchType type, String value, UUID categoryId, int priority, Instant createdAt) {
    }

    /** What rules look at: the transaction's merchant and the counterparty text of every message proving it. */
    record Facts(UUID merchantId, List<String> counterparties) {
    }

    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    /**
     * Highest priority wins; ties → MERCHANT &gt; PERSON &gt; KEYWORD; then the longer (more specific) keyword; then
     * the older rule; then id — always one deterministic winner.
     */
    static final Comparator<Rule> PRECEDENCE = Comparator.comparingInt(Rule::priority).reversed()
            .thenComparingInt(r -> r.type().ordinal())
            .thenComparing(Comparator.comparingInt((Rule r) -> r.type() == MatchType.KEYWORD ? r.value().length() : 0)
                    .reversed())
            .thenComparing(Rule::createdAt)
            .thenComparing(Rule::id);

    private RuleEngine() {
    }

    static Optional<Rule> winner(List<Rule> rules, Facts facts) {
        return rules.stream().filter(r -> matches(r, facts)).min(PRECEDENCE);
    }

    /** MERCHANT / PERSON: the transaction's merchant; KEYWORD: case-insensitive substring of a counterparty. */
    static boolean matches(Rule r, Facts facts) {
        return switch (r.type()) {
            case MERCHANT, PERSON -> facts.merchantId() != null && facts.merchantId().toString().equals(r.value());
            case KEYWORD -> {
                String keyword = normalise(r.value());
                yield !keyword.isEmpty() && facts.counterparties().stream()
                        .anyMatch(c -> c != null && normalise(c).contains(keyword));
            }
        };
    }

    static String normalise(String s) {
        return WHITESPACE.matcher(s.toLowerCase(Locale.ROOT)).replaceAll(" ").strip();
    }
}
