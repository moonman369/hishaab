package in.moonman.hishaab.categorise;

import static org.assertj.core.api.Assertions.assertThat;

import in.moonman.hishaab.categorise.CategoryService.CategoryInput;
import in.moonman.hishaab.categorise.CategoryService.MatchType;
import in.moonman.hishaab.categorise.CategoryService.RuleInput;
import in.moonman.hishaab.ingest.ProcessingService;
import in.moonman.hishaab.ingest.SmsId;
import in.moonman.hishaab.match.MerchantService;
import in.moonman.hishaab.support.IntegrationTest;
import java.net.http.HttpResponse;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * SPEC-043 rules through the real pipeline (synthetic SBI UPI debits, HLD D-25), plus AC-034-1. Each test uses a
 * fresh SBI account (70xx–73xx), tagged payees and keywords, so rules cannot reach other tests' transactions.
 */
class CategoryRulesIT extends IntegrationTest {

    private static final AtomicInteger NEXT = new AtomicInteger(7000 + ThreadLocalRandom.current().nextInt(300));
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final LocalDateTime DAY = LocalDateTime.of(2026, 11, 10, 10, 0);

    @Autowired
    ProcessingService processing;

    @Autowired
    CategoryService categories;

    @Autowired
    MerchantService merchants;

    private String last4;
    private String tag;
    private int minute;

    @BeforeEach
    void setUp() {
        last4 = String.valueOf(NEXT.getAndIncrement());
        tag = UUID.randomUUID().toString().substring(0, 6).toUpperCase(Locale.ROOT);
    }

    @Test
    void AC_043_03_keywordRuleCategorisesNewMatchingTransactions() {
        UUID travel = category("Travel " + tag);
        categories.createRule(new RuleInput(MatchType.KEYWORD, "irctc " + tag, travel, null));

        String raw = debit("IRCTC " + tag + " TICKETS");
        String other = debit("Ravi Tea " + tag);
        processing.processPending();

        assertThat(txn(raw)).containsEntry("category_id", travel).containsEntry("category_source", "RULE");
        assertThat(txn(other)).containsEntry("category_source", "NONE");
    }

    @Test
    void merchantRuleAndApplyPastNeverTouchYourChoice() {
        String first = debit("Corner Store " + tag);
        String second = debit("Corner Store " + tag);
        String third = debit("Corner Store " + tag);
        processing.processPending();
        UUID merchant = (UUID) txn(first).get("merchant_id");
        UUID mine = category("Mine " + tag);
        UUID groceries = category("Groceries " + tag);
        categories.setTransactionCategory(txnId(second), mine);

        var rule = categories.upsertMerchantRule(merchant, groceries);
        HttpResponse<String> applied = postJsonAuthenticated("/api/v1/rules/" + rule.id() + "/apply-past", "{}");

        assertThat(applied.statusCode()).as(applied.body()).isEqualTo(200);
        assertThat(json(applied).path("updated").asInt()).isEqualTo(2);
        assertThat(txn(first)).containsEntry("category_id", groceries).containsEntry("category_source", "RULE");
        assertThat(txn(third)).containsEntry("category_id", groceries);
        assertThat(txn(second)).containsEntry("category_id", mine).containsEntry("category_source", "USER");

        String later = debit("Corner Store " + tag);
        processing.processPending();
        assertThat(txn(later)).containsEntry("category_id", groceries).containsEntry("category_source", "RULE");
    }

    @Test
    void alwaysAskMerchantsAreNeverRuled() {
        String first = debit("Mixed Bazaar " + tag);
        processing.processPending();
        UUID merchant = (UUID) txn(first).get("merchant_id");
        jdbc.update("UPDATE merchant SET always_ask = true WHERE id = ?", merchant);
        categories.upsertMerchantRule(merchant, category("Shop " + tag));

        String second = debit("Mixed Bazaar " + tag);
        processing.processPending();

        assertThat(txn(second)).containsEntry("category_source", "NONE");
    }

    @Test
    void AC_034_01_yourCategorySurvivesRebuildAndFollowsADeletedCategory() {
        UUID food = category("Food " + tag);
        UUID other = category("Other " + tag);
        categories.createRule(new RuleInput(MatchType.KEYWORD, "biryani " + tag, other, 10));
        String rawA = debit("Biryani " + tag + " House");
        String rawB = debit("Plain " + tag);
        processing.processPending();
        categories.setTransactionCategory(txnId(rawA), food);  // beats the keyword rule
        UUID doomed = category("Doomed " + tag);
        categories.setTransactionCategory(txnId(rawB), doomed);
        categories.delete(doomed, other);

        processing.reprocessAll();

        assertThat(txn(rawA)).containsEntry("category_id", food).containsEntry("category_source", "USER");
        assertThat(txn(rawB)).containsEntry("category_id", other).containsEntry("category_source", "USER");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM review_item WHERE type = 'ORPHAN_OVERRIDE' AND raw_message_id IN (?, ?)""",
                Integer.class, rawA, rawB)).isZero();
    }

    @Test
    void clearingYourChoiceLetsTheRulesDecideAgain() {
        UUID ruled = category("Ruled " + tag);
        categories.createRule(new RuleInput(MatchType.KEYWORD, "clearme " + tag, ruled, null));
        String raw = debit("CLEARME " + tag);
        processing.processPending();
        categories.setTransactionCategory(txnId(raw), category("Manual " + tag));

        categories.clearTransactionCategory(txnId(raw));

        assertThat(txn(raw)).containsEntry("category_id", ruled).containsEntry("category_source", "RULE");
    }

    @Test
    void mergingMerchantsMovesTheirRules() {
        String a = debit("Alpha Mart " + tag);
        String b = debit("Beta Mart " + tag);
        processing.processPending();
        UUID from = (UUID) txn(a).get("merchant_id");
        UUID into = (UUID) txn(b).get("merchant_id");
        var rule = categories.upsertMerchantRule(from, category("Marts " + tag));

        merchants.merge(from, into);

        assertThat(jdbc.queryForObject("SELECT match_value FROM category_rule WHERE id = ?", String.class, rule.id()))
                .isEqualTo(into.toString());
    }

    // --- helpers --------------------------------------------------------------------------------------------

    private UUID category(String name) {
        return categories.create(new CategoryInput(name, null, null, null)).id();
    }

    private String debit(String payee) {
        LocalDateTime at = DAY.plusMinutes(minute++);
        String ref = "6" + String.format("%011d", ThreadLocalRandom.current().nextLong(100_000_000_000L));
        String body = "Dear UPI user A/C X" + last4 + " debited by " + (100 + minute) + ".0 on date "
                + DAY.format(DateTimeFormatter.ofPattern("ddMMMyy", Locale.ENGLISH)) + " trf to " + payee
                + " Refno " + ref + ". If not u? call 1800000000. -SBI";
        long ms = at.atZone(IST).toInstant().toEpochMilli();
        String id = SmsId.of("VM-SBIUPI-S", body, ms);
        jdbc.update("INSERT INTO raw_message (id, source, sender, body, received_at, status) VALUES (?, 'SMS', ?, ?, ?, 'NEW')",
                id, "VM-SBIUPI-S", body, new Timestamp(ms));
        return id;
    }

    private Map<String, Object> txn(String rawMessageId) {
        return jdbc.queryForMap("""
                SELECT t.* FROM transaction t JOIN transaction_evidence e ON e.transaction_id = t.id
                JOIN parsed_record p ON p.id = e.parsed_record_id WHERE p.raw_message_id = ?""", rawMessageId);
    }

    private UUID txnId(String rawMessageId) {
        return (UUID) txn(rawMessageId).get("id");
    }
}
