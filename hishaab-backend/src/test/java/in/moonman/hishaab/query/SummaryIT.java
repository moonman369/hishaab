package in.moonman.hishaab.query;

import static org.assertj.core.api.Assertions.assertThat;

import in.moonman.hishaab.match.AccountService;
import in.moonman.hishaab.parse.ParsedMessage.AccountType;
import in.moonman.hishaab.parse.ParsedMessage.Bank;
import in.moonman.hishaab.support.IntegrationTest;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

/**
 * SPEC-041 against a hand-built month on a fresh account (every call filters on it). Transactions and instalments
 * are inserted directly so the expected totals can be computed by hand; investments are inactive so SPEC-046
 * matching never sees them.
 */
class SummaryIT extends IntegrationTest {

    private static final String NOV = "from=2026-11-01&to=2026-11-30";

    @Autowired
    AccountService accounts;

    private UUID account;
    private String tag;

    @BeforeEach
    void setUp() {
        tag = UUID.randomUUID().toString().substring(0, 6).toUpperCase(Locale.ROOT);
        account = freshAccount();
    }

    @Test
    void AC_041_01_and_02_aMonthOfEverythingMatchesHandComputedTotals() {
        UUID food = category("Food " + tag, null);
        UUID groceries = category("Groceries", food);
        UUID travel = category("Travel " + tag, null);
        UUID shop = merchant("Shop " + tag);

        UUID groceryRun = txn(45_000, "DR", "SPEND", "CONFIRMED", "2026-11-03T06:00:00Z", groceries, shop, null);
        txn(30_000, "DR", "SPEND", "CONFIRMED", "2026-11-04T06:00:00Z", travel, null, null);
        txn(25_000, "DR", "SPEND", "CONFIRMED", "2026-11-10T06:00:00Z", null, null, null);
        txn(1_000, "DR", "SPEND", "CONFIRMED", "2026-10-31T18:45:00Z", null, null, null);   // 00:15 IST on 1 Nov
        txn(99_000, "DR", "SPEND", "CONFIRMED", "2026-10-31T18:00:00Z", null, null, null);  // 23:30 IST on 31 Oct
        txn(5_000, "CR", "REFUND", "CONFIRMED", "2026-11-06T06:00:00Z", null, shop, groceryRun);
        txn(200_000, "DR", "CC_PAYMENT", "CONFIRMED", "2026-11-07T06:00:00Z", null, null, null);
        txn(50_000, "DR", "TRANSFER", "CONFIRMED", "2026-11-08T06:00:00Z", null, null, null);
        UUID reversed = txn(12_000, "DR", "REVERSAL", "HIDDEN", "2026-11-09T06:00:00Z", null, null, null);
        txn(12_000, "CR", "REVERSAL", "HIDDEN", "2026-11-09T07:00:00Z", null, null, reversed);
        txn(7_000, "DR", "SPEND", "PENDING", "2026-11-11T06:00:00Z", null, null, null);
        txn(500_000, "CR", "INCOME", "CONFIRMED", "2026-11-01T06:00:00Z", null, null, null);
        // Two SIPs: one confirmed by its bank debit, one only by the fund house (no transaction at all).
        UUID sipDebit = txn(100_000, "DR", "INVESTMENT", "CONFIRMED", "2026-11-05T06:00:00Z", null, null, null);
        UUID withDebit = instalment(100_000, "CONFIRMED");
        jdbc.update("INSERT INTO instalment_evidence (id, instalment_id, kind, transaction_id) VALUES (?, ?, 'BANK_DEBIT', ?)",
                UUID.randomUUID(), withDebit, sipDebit);
        instalment(50_000, "CONFIRMED");
        instalment(70_000, "MISSED");                                                        // not paid: not invested
        txn(20_000, "DR", "INVESTMENT", "CONFIRMED", "2026-11-12T06:00:00Z", null, null, null); // no instalment

        JsonNode s = summary(NOV + "&accountId=" + account + "&groupBy=category");

        long spent = 45_000 - 5_000 + 30_000 + 25_000 + 1_000;
        assertThat(s.path("spentPaise").asLong()).isEqualTo(spent);
        assertThat(s.path("refundsPaise").asLong()).isEqualTo(5_000);
        assertThat(s.path("receivedPaise").asLong()).isEqualTo(500_000);
        assertThat(s.path("pendingPaise").asLong()).isEqualTo(7_000);
        assertThat(s.path("pendingCount").asLong()).isEqualTo(1);
        assertThat(s.path("investedPaise").asLong()).isEqualTo(100_000 + 50_000 + 20_000); // SIPs only here
        assertThat(s.path("sourceMode").asString()).isEqualTo("SMS_ONLY");
        assertThat(s.path("mail").path("status").asString()).isEqualTo("DISCONNECTED");

        Map<String, Long> byCategory = groups(s);
        assertThat(byCategory).containsExactlyInAnyOrderEntriesOf(Map.of(
                "Food " + tag, 40_000L, "Travel " + tag, 30_000L, "Uncategorised", 26_000L));
        assertThat(byCategory.values().stream().mapToLong(Long::longValue).sum()).isEqualTo(spent); // AC-041-2

        for (String by : new String[]{"merchant", "account", "day", "week", "month"}) {
            JsonNode g = summary(NOV + "&accountId=" + account + "&groupBy=" + by);
            assertThat(groups(g).values().stream().mapToLong(Long::longValue).sum()).as(by).isEqualTo(spent);
        }
        assertThat(groups(summary(NOV + "&accountId=" + account + "&groupBy=month"))).containsOnlyKeys("2026-11");
        assertThat(groups(summary(NOV + "&accountId=" + account + "&groupBy=merchant")))
                .containsEntry("Shop " + tag, 40_000L).containsEntry("Unknown merchant", 56_000L);
    }

    /**
     * Ayan, 2026-12-04: inflow = every confirmed credit except your own money moving (self transfers and card bill
     * payments). Pending and hidden credits are left out, like every other total.
     */
    @Test
    void inflowIsEveryConfirmedCreditExceptOwnMoneyMoving() {
        txn(500_000, "CR", "INCOME", "CONFIRMED", "2026-11-01T06:00:00Z", null, null, null);
        UUID purchase = txn(9_000, "DR", "SPEND", "CONFIRMED", "2026-11-02T06:00:00Z", null, null, null);
        txn(5_000, "CR", "REFUND", "CONFIRMED", "2026-11-03T06:00:00Z", null, null, purchase);
        txn(3_000, "CR", "INVESTMENT", "CONFIRMED", "2026-11-04T06:00:00Z", null, null, null);   // a redemption
        txn(50_000, "CR", "TRANSFER", "CONFIRMED", "2026-11-05T06:00:00Z", null, null, null);    // from your other bank
        txn(20_000, "CR", "CC_PAYMENT", "CONFIRMED", "2026-11-06T06:00:00Z", null, null, null);  // card bill paid
        txn(7_000, "CR", "INCOME", "PENDING", "2026-11-07T06:00:00Z", null, null, null);
        txn(1_000, "CR", "REVERSAL", "HIDDEN", "2026-11-08T06:00:00Z", null, null, null);
        txn(4_000, "CR", "INCOME", "CONFIRMED", "2026-10-31T18:00:00Z", null, null, null);       // 23:30 IST, October

        JsonNode s = summary(NOV + "&accountId=" + account);

        assertThat(s.path("inflowPaise").asLong()).isEqualTo(500_000 + 5_000 + 3_000);
        assertThat(s.path("receivedPaise").asLong()).isEqualTo(500_000);
    }

    @Test
    void AC_046_11_and_AC_045_11_sipsCountAsInvestedNeverAsSpend() {
        txn(500_000, "DR", "SPEND", "CONFIRMED", "2026-11-02T06:00:00Z", null, null, null);
        UUID debit = txn(100_000, "DR", "INVESTMENT", "CONFIRMED", "2026-11-05T06:00:00Z", null, null, null);
        UUID confirmed = instalment(100_000, "CONFIRMED");
        jdbc.update("INSERT INTO instalment_evidence (id, instalment_id, kind, transaction_id) VALUES (?, ?, 'BANK_DEBIT', ?)",
                UUID.randomUUID(), confirmed, debit);
        instalment(200_000, "MARKED_PAID"); // a SIP with no messages, marked by you

        JsonNode s = summary(NOV + "&accountId=" + account);

        assertThat(s.path("spentPaise").asLong()).isEqualTo(500_000);
        assertThat(s.path("investedPaise").asLong()).isEqualTo(300_000);
        assertThat(s.path("groups").isNull() || s.path("groups").isMissingNode()).isTrue();
    }

    @Test
    void aRefundCountsInTheMonthItArrivesUnderThePurchasesCategory() {
        UUID food = category("Food " + tag, null);
        UUID shop = merchant("Shop " + tag);
        UUID purchase = txn(80_000, "DR", "SPEND", "CONFIRMED", "2026-11-20T06:00:00Z", food, shop, null);
        txn(30_000, "CR", "REFUND", "CONFIRMED", "2026-12-03T06:00:00Z", null, shop, purchase);
        txn(10_000, "DR", "SPEND", "CONFIRMED", "2026-12-05T06:00:00Z", null, null, null);

        JsonNode nov = summary(NOV + "&accountId=" + account + "&groupBy=category");
        JsonNode dec = summary("from=2026-12-01&to=2026-12-31&accountId=" + account + "&groupBy=category");

        assertThat(nov.path("spentPaise").asLong()).isEqualTo(80_000);
        assertThat(nov.path("refundsPaise").asLong()).isZero();
        assertThat(dec.path("spentPaise").asLong()).isEqualTo(10_000 - 30_000);
        assertThat(dec.path("refundsPaise").asLong()).isEqualTo(30_000);
        assertThat(groups(dec)).containsEntry("Food " + tag, -30_000L).containsEntry("Uncategorised", 10_000L);
        assertThat(groups(summary("from=2026-12-01&to=2026-12-31&accountId=" + account + "&groupBy=month")))
                .containsExactly(Map.entry("2026-12", -20_000L));
        // the purchase's category decides where the refund lands, even when filtering by category
        assertThat(summary("from=2026-12-01&to=2026-12-31&accountId=" + account + "&categoryId=" + food)
                .path("spentPaise").asLong()).isEqualTo(-30_000);
    }

    @Test
    void aRefundOfASplitPurchaseStillReducesSpend() {
        UUID food = category("Food " + tag, null);
        UUID home = category("Home " + tag, null);
        UUID purchase = txn(100_000, "DR", "SPEND", "HIDDEN", "2026-11-10T06:00:00Z", food, null, null);
        UUID a = txn(60_000, "DR", "SPEND", "CONFIRMED", "2026-11-10T06:00:00Z", food, null, null);
        UUID b = txn(40_000, "DR", "SPEND", "CONFIRMED", "2026-11-10T06:00:00Z", home, null, null);
        jdbc.update("UPDATE transaction SET parent_txn_id = ? WHERE id IN (?, ?)", purchase, a, b);
        txn(25_000, "CR", "REFUND", "CONFIRMED", "2026-11-12T06:00:00Z", null, null, purchase);
        UUID hidden = txn(9_000, "DR", "SPEND", "HIDDEN", "2026-11-10T06:00:00Z", food, null, null);
        txn(9_000, "CR", "REFUND", "CONFIRMED", "2026-11-12T06:00:00Z", null, null, hidden); // not split: never counted

        JsonNode s = summary(NOV + "&accountId=" + account + "&groupBy=category");

        assertThat(s.path("spentPaise").asLong()).isEqualTo(75_000);
        assertThat(s.path("refundsPaise").asLong()).isEqualTo(25_000);
        assertThat(groups(s)).containsEntry("Food " + tag, 35_000L).containsEntry("Home " + tag, 40_000L);
    }

    @Test
    void withoutDatesTheCurrentMonthIsUsed() {
        JsonNode s = summary("accountId=" + account);

        LocalDate today = LocalDate.now(ZoneId.of("Asia/Kolkata"));
        assertThat(s.path("from").asString()).isEqualTo(today.withDayOfMonth(1).toString());
        assertThat(s.path("to").asString()).isEqualTo(today.withDayOfMonth(today.lengthOfMonth()).toString());
        assertThat(s.path("spentPaise").asLong()).isZero();
    }

    @Test
    void badGroupByIs400() {
        var response = getAuthenticated("/api/v1/summary?groupBy=year");

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(json(response).path("code").asString()).isEqualTo("VALIDATION_FAILED");
    }

    // --- helpers --------------------------------------------------------------------------------------------

    private UUID freshAccount() {
        for (int attempt = 0; attempt < 50; attempt++) {
            String last4 = String.valueOf(2000 + ThreadLocalRandom.current().nextInt(999));
            AccountService.AccountRef ref = accounts.resolve(Bank.SBI, last4, AccountType.SAVINGS).orElseThrow();
            if (ref.created()) {
                return ref.id();
            }
        }
        throw new IllegalStateException("no free account number");
    }

    private UUID txn(long paise, String direction, String kind, String status, String at, UUID category,
                     UUID merchant, UUID linked) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO transaction (id, amount_paise, direction, txn_time, account_id, merchant_id, channel, kind,
                                         status, category_id, category_source, linked_txn_id)
                VALUES (?, ?, ?, ?, ?, ?, 'UPI', ?, ?, ?, ?, ?)""",
                id, paise, direction, Timestamp.from(Instant.parse(at)), account, merchant, kind, status, category,
                category == null ? "NONE" : "RULE", linked);
        return id;
    }

    /** An inactive SIP on this account due 2026-11-05 with one instalment in the given status. */
    private UUID instalment(long paise, String status) {
        UUID investment = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO investment (id, name, type, amount_paise, account_id, frequency, schedule_day, start_date,
                                        tracked_from, active)
                VALUES (?, ?, 'SIP', ?, ?, 'MONTHLY', 5, DATE '2026-11-05', DATE '2026-11-05', false)""",
                investment, "SIP " + tag + " " + paise, paise, account);
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO instalment (id, investment_id, due_date, expected_paise, status)
                VALUES (?, ?, DATE '2026-11-05', ?, ?)""", id, investment, paise, status);
        return id;
    }

    private UUID category(String name, UUID parent) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO category (id, name, parent_id) VALUES (?, ?, ?)", id, name, parent);
        return id;
    }

    private UUID merchant(String name) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO merchant (id, name, type) VALUES (?, ?, 'MERCHANT')", id, name);
        return id;
    }

    private JsonNode summary(String query) {
        var response = getAuthenticated("/api/v1/summary?" + query);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return json(response);
    }

    private static Map<String, Long> groups(JsonNode summary) {
        Map<String, Long> result = new HashMap<>();
        summary.path("groups").values().forEach(g -> result.put(g.path("label").asString(), g.path("spentPaise").asLong()));
        return result;
    }
}
