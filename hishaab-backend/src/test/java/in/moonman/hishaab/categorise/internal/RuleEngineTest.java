package in.moonman.hishaab.categorise.internal;

import static org.assertj.core.api.Assertions.assertThat;

import in.moonman.hishaab.categorise.CategoryService.MatchType;
import in.moonman.hishaab.categorise.internal.RuleEngine.Facts;
import in.moonman.hishaab.categorise.internal.RuleEngine.Rule;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** SPEC-043 R-043-3, pure. */
class RuleEngineTest {

    private static final UUID MERCHANT = UUID.randomUUID();
    private static final Instant T = Instant.parse("2026-11-01T00:00:00Z");

    private static Rule rule(MatchType type, String value, int priority, int ageSeconds) {
        return new Rule(UUID.randomUUID(), type, value, UUID.randomUUID(), priority, T.minusSeconds(ageSeconds));
    }

    private static Facts facts(String... counterparties) {
        return new Facts(MERCHANT, List.of(counterparties));
    }

    @Test
    void AC_043_03_keywordIsACaseInsensitiveSubstringOfTheCounterparty() {
        Rule irctc = rule(MatchType.KEYWORD, "IRCTC", 0, 0);

        assertThat(RuleEngine.winner(List.of(irctc), facts("irctc  ticket booking"))).contains(irctc);
        assertThat(RuleEngine.winner(List.of(irctc), facts("Ravi Tea Corner"))).isEmpty();
        assertThat(RuleEngine.winner(List.of(rule(MatchType.KEYWORD, "ticket booking", 0, 0)),
                facts("IRCTC TICKET\nBOOKING"))).isPresent();
    }

    @Test
    void higherPriorityWins() {
        Rule merchant = rule(MatchType.MERCHANT, MERCHANT.toString(), 0, 0);
        Rule keyword = rule(MatchType.KEYWORD, "irctc", 5, 0);

        assertThat(RuleEngine.winner(List.of(merchant, keyword), facts("IRCTC"))).contains(keyword);
    }

    @Test
    void tiesGoMerchantThenPersonThenKeyword() {
        Rule merchant = rule(MatchType.MERCHANT, MERCHANT.toString(), 0, 0);
        Rule person = rule(MatchType.PERSON, MERCHANT.toString(), 0, 0);
        Rule keyword = rule(MatchType.KEYWORD, "irctc", 0, 100);

        assertThat(RuleEngine.winner(List.of(keyword, person, merchant), facts("IRCTC"))).contains(merchant);
        assertThat(RuleEngine.winner(List.of(keyword, person), facts("IRCTC"))).contains(person);
    }

    @Test
    void amongKeywordsTheLongerOneThenTheOlderOneWins() {
        Rule shortOne = rule(MatchType.KEYWORD, "irctc", 0, 100);
        Rule longOne = rule(MatchType.KEYWORD, "irctc tatkal", 0, 0);
        Rule olderTwin = rule(MatchType.KEYWORD, "tatkal irctc", 0, 50);
        Rule newerTwin = rule(MatchType.KEYWORD, "irctc tatkal", 0, 10);

        assertThat(RuleEngine.winner(List.of(shortOne, longOne), facts("IRCTC TATKAL"))).contains(longOne);
        assertThat(RuleEngine.winner(List.of(newerTwin, olderTwin), facts("irctc tatkal irctc"))).contains(olderTwin);
    }

    @Test
    void merchantRulesNeedTheTransactionsMerchant() {
        Rule other = rule(MatchType.MERCHANT, UUID.randomUUID().toString(), 0, 0);

        assertThat(RuleEngine.winner(List.of(other), facts("anything"))).isEmpty();
        assertThat(RuleEngine.winner(List.of(rule(MatchType.MERCHANT, MERCHANT.toString(), 0, 0)),
                new Facts(null, List.of()))).isEmpty();
    }
}
