package in.moonman.hishaab.match;

import static org.assertj.core.api.Assertions.assertThat;

import in.moonman.hishaab.ingest.ProcessingService;
import in.moonman.hishaab.ingest.SmsId;
import in.moonman.hishaab.parse.ParsedMessage.AccountType;
import in.moonman.hishaab.support.FixedClock;
import in.moonman.hishaab.support.IntegrationTest;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import tools.jackson.databind.JsonNode;

/**
 * Current balances (Ayan, 2026-12-04): the newest known balance (one you set, or one printed in an SMS) plus the
 * credits and minus the debits after it. "Today" fixed at 2026-11-18. Synthetic Axis shapes (HLD D-25); each test
 * uses a fresh account number (71xx–78xx) and asserts only on it.
 */
@Import(FixedClock.class)
class BalancesIT extends IntegrationTest {

    private static final AtomicInteger NEXT = new AtomicInteger(7100 + ThreadLocalRandom.current().nextInt(700));
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final LocalDate TODAY = LocalDate.of(2026, 11, 18);

    @Autowired
    ProcessingService processing;

    @Autowired
    AccountService accounts;

    private String last4;
    private String tag;

    @BeforeEach
    void setUp() {
        last4 = String.valueOf(NEXT.getAndIncrement());
        tag = UUID.randomUUID().toString().substring(0, 6).toUpperCase(Locale.ROOT);
    }

    @Test
    void withoutAnyKnownBalanceTheAccountSaysSo() {
        cardDebit("100.00", null, TODAY.minusDays(3).atTime(10, 0));
        processing.processPending();

        JsonNode mine = mine(balances());
        assertThat(mine.path("amountPaise").isNull()).isTrue();
        assertThat(mine.path("anchorSource").isNull()).isTrue();
    }

    @Test
    void aPrintedBalancePlusLaterFlowsIsTheCurrentBalance() {
        cardDebit("100.00", "10000.00", TODAY.minusDays(3).atTime(10, 0));
        cardDebit("450.00", null, TODAY.minusDays(2).atTime(10, 0));
        credit("1000.00", TODAY.minusDays(1).atTime(10, 0));
        processing.processPending();

        JsonNode mine = mine(balances());
        assertThat(mine.path("amountPaise").asLong()).isEqualTo(1_000_000 - 45_000 + 100_000);
        assertThat(mine.path("anchorSource").asString()).isEqualTo("SMS");
        assertThat(mine.path("anchorPaise").asLong()).isEqualTo(1_000_000);
        assertThat(mine.path("asOf").asString()).isEqualTo(istInstant(TODAY.minusDays(1).atTime(10, 0)));
    }

    @Test
    void aBalanceYouSetIsUsedWhenItIsNewerThanThePrintedOne() {
        cardDebit("100.00", "10000.00", TODAY.minusDays(3).atTime(10, 0));
        cardDebit("450.00", null, TODAY.minusDays(2).atTime(10, 0));
        credit("1000.00", TODAY.minusDays(1).atTime(10, 0));
        processing.processPending();

        HttpResponse<String> set = put("/api/v1/accounts/" + accountId() + "/balance",
                "{\"amountPaise\":2000000,\"asOf\":\"" + istInstant(TODAY.minusDays(2).atTime(12, 0)) + "\"}");
        assertThat(set.statusCode()).as(set.body()).isEqualTo(200);

        JsonNode mine = mine(balances());
        assertThat(mine.path("amountPaise").asLong()).isEqualTo(2_000_000 + 100_000); // only the later credit
        assertThat(mine.path("anchorSource").asString()).isEqualTo("USER");

        // an older balance you set loses to a newer printed one
        put("/api/v1/accounts/" + accountId() + "/balance",
                "{\"amountPaise\":5000000,\"asOf\":\"" + istInstant(TODAY.minusDays(5).atTime(9, 0)) + "\"}");
        assertThat(mine(balances()).path("anchorSource").asString()).isEqualTo("SMS");

        // removing it goes back to the printed one
        HttpResponse<String> removed = send(request("/api/v1/accounts/" + accountId() + "/balance")
                .header("Authorization", basic(TEST_USER, TEST_PASSWORD)).DELETE().build());
        assertThat(removed.statusCode()).isEqualTo(204);
        assertThat(mine(balances()).path("amountPaise").asLong()).isEqualTo(1_000_000 - 45_000 + 100_000);
    }

    @Test
    void withNoSmsBalanceTheOneYouSetIsTheStart() {
        cardDebit("100.00", null, TODAY.minusDays(3).atTime(10, 0));
        cardDebit("250.00", null, TODAY.minusDays(1).atTime(10, 0));
        processing.processPending();

        put("/api/v1/accounts/" + accountId() + "/balance",
                "{\"amountPaise\":300000,\"asOf\":\"" + istInstant(TODAY.minusDays(2).atTime(0, 0)) + "\"}");

        JsonNode b = balances();
        JsonNode mine = mine(b);
        assertThat(mine.path("amountPaise").asLong()).isEqualTo(300_000 - 25_000);
        long listed = 0;
        for (JsonNode a : b.path("accounts")) {
            listed += a.path("amountPaise").asLong(0);
        }
        assertThat(b.path("totalPaise").asLong()).as("the total is the server's sum of the listed balances").isEqualTo(listed);
    }

    @Test
    void settingABalanceIsCheckedAndOnlyForSavingsAccounts() {
        cardDebit("100.00", null, TODAY.minusDays(3).atTime(10, 0));
        processing.processPending();

        HttpResponse<String> future = put("/api/v1/accounts/" + accountId() + "/balance",
                "{\"amountPaise\":100,\"asOf\":\"" + istInstant(TODAY.plusDays(2).atTime(9, 0)) + "\"}");
        assertThat(future.statusCode()).isEqualTo(400);
        assertThat(json(future).path("code").asString()).isEqualTo("INVALID_BALANCE");

        HttpResponse<String> missing = put("/api/v1/accounts/" + accountId() + "/balance", "{\"asOf\":\"2026-11-10T00:00:00Z\"}");
        assertThat(missing.statusCode()).isEqualTo(400);

        HttpResponse<String> unknown = put("/api/v1/accounts/" + UUID.randomUUID() + "/balance", "{\"amountPaise\":100}");
        assertThat(unknown.statusCode()).isEqualTo(404);

        String cardLast4 = String.valueOf(NEXT.getAndIncrement()); // (bank, last4) is unique: a card needs its own number
        String card = "Spent INR 450.00 \nusing Axis Bank Credit Card no. XX" + cardLast4 + " on "
                + TODAY.minusDays(2).format(DateTimeFormatter.ofPattern("dd-MM-yy")) + " 15:49:48 IST at \nSHOP " + tag
                + ". \nAvl limit: INR 90000.00. Not you? SMS BLOCK " + cardLast4 + " to +919000000000.";
        sms(card, TODAY.minusDays(2).atTime(15, 50));
        processing.processPending();
        UUID cardId = accounts.list().stream()
                .filter(a -> a.last4().equals(cardLast4) && a.type() == AccountType.CREDIT_CARD)
                .findFirst().orElseThrow().id();
        HttpResponse<String> onCard = put("/api/v1/accounts/" + cardId + "/balance", "{\"amountPaise\":100}");
        assertThat(onCard.statusCode()).isEqualTo(400);
        assertThat(json(onCard).path("code").asString()).isEqualTo("BALANCE_NOT_SUPPORTED");
    }

    // --- helpers --------------------------------------------------------------------------------------------

    private JsonNode balances() {
        HttpResponse<String> response = getAuthenticated("/api/v1/balances");
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return json(response);
    }

    private JsonNode mine(JsonNode balances) {
        for (JsonNode a : balances.path("accounts")) {
            if (a.path("accountId").asString().equals(accountId().toString())) {
                return a;
            }
        }
        throw new AssertionError("account XX" + last4 + " not in " + balances);
    }

    private UUID accountId() {
        return accounts.list().stream()
                .filter(a -> a.last4().equals(last4) && a.type() == AccountType.SAVINGS)
                .findFirst().orElseThrow().id();
    }

    private HttpResponse<String> put(String path, String body) {
        return send(request(path).header("Authorization", basic(TEST_USER, TEST_PASSWORD))
                .header("Content-Type", "application/json").PUT(HttpRequest.BodyPublishers.ofString(body)).build());
    }

    private static String istInstant(LocalDateTime at) {
        return at.atZone(IST).toInstant().toString();
    }

    private void cardDebit(String amount, String balance, LocalDateTime at) {
        String body = "INR " + amount + " debited from A/c no. XX20" + last4 + " on SHOP " + tag + "  "
                + at.format(DateTimeFormatter.ofPattern("dd-MM-yyyy HH:mm:ss")) + " IST."
                + (balance == null ? "" : " Avl bal: INR " + balance + ".")
                + " Not you? SMS BLOCKCARD XX8820 to +919000000000 - Axis Bank";
        sms(body, at.plusMinutes(1));
    }

    private void credit(String amount, LocalDateTime at) {
        String body = "INR " + amount + " credited to Axis Bank A/c XX" + last4 + " on "
                + at.format(DateTimeFormatter.ofPattern("dd-MM-yy")) + " at "
                + at.format(DateTimeFormatter.ofPattern("HH:mm:ss")) + " IST. Ref: SALARY" + tag + ".";
        sms(body, at.plusMinutes(1));
    }

    private void sms(String body, LocalDateTime receivedAt) {
        long ms = receivedAt.atZone(IST).toInstant().toEpochMilli();
        String sender = "AX-AXISBK-S";
        jdbc.update("INSERT INTO raw_message (id, source, sender, body, received_at, status) VALUES (?, 'SMS', ?, ?, ?, 'NEW')",
                SmsId.of(sender, body, ms), sender, body, new Timestamp(ms));
    }

}
