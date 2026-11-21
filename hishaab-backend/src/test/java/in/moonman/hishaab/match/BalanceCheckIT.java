package in.moonman.hishaab.match;

import static org.assertj.core.api.Assertions.assertThat;

import in.moonman.hishaab.ingest.ProcessingService;
import in.moonman.hishaab.ingest.SmsId;
import in.moonman.hishaab.match.AccountService.AccountView;
import in.moonman.hishaab.support.FixedClock;
import in.moonman.hishaab.support.IntegrationTest;
import java.net.http.HttpResponse;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import tools.jackson.databind.JsonNode;

/**
 * SPEC-035 through the real pipeline, "today" fixed at 2026-11-18 (shared with InvestmentIT's context).
 * Synthetic Axis shapes (HLD D-25); each test uses a fresh account number (61xx–68xx) and asserts only on it.
 */
@Import(FixedClock.class)
class BalanceCheckIT extends IntegrationTest {

    private static final AtomicInteger NEXT = new AtomicInteger(6100 + ThreadLocalRandom.current().nextInt(700));
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final LocalDate TODAY = LocalDate.of(2026, 11, 18);

    @Autowired
    ProcessingService processing;

    @Autowired
    BalanceCheck check;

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
    void AC_035_01_balancesThatAddUpAreNoGap() {
        cardDebit("100.00", "10000.00", TODAY.minusDays(3).atTime(10, 0));
        cardDebit("450.00", "9550.00", TODAY.minusDays(2).atTime(10, 0));
        processing.processPending();

        check.run();

        assertThat(items("BALANCE_GAP")).isEmpty();
        assertThat(account().balanceStatus()).isEqualTo(BalanceCheck.Status.OK);
    }

    @Test
    void AC_035_02_and_03_aGapIsReportedAndClosesWhenTheMissingDebitArrives() {
        cardDebit("100.00", "10000.00", TODAY.minusDays(3).atTime(10, 0));
        cardDebit("450.00", "9000.00", TODAY.minusDays(2).atTime(10, 0));
        processing.processPending();

        check.run();

        List<Map<String, Object>> gaps = items("BALANCE_GAP");
        assertThat(gaps).hasSize(1);
        JsonNode payload = JSON.readTree((String) gaps.getFirst().get("payload"));
        assertThat(payload.path("expectedPaise").asLong()).isEqualTo(955_000L);
        assertThat(payload.path("actualPaise").asLong()).isEqualTo(900_000L);
        assertThat(account().balanceStatus()).isEqualTo(BalanceCheck.Status.GAP);

        cardDebit("550.00", null, TODAY.minusDays(3).atTime(18, 0)); // late SMS for the missing debit
        processing.processPending();
        check.run();

        assertThat(items("BALANCE_GAP")).singleElement().extracting(r -> r.get("status")).isEqualTo("AUTO_CLOSED");
        assertThat(account().balanceStatus()).isEqualTo(BalanceCheck.Status.OK);
    }

    @Test
    void AC_035_04_and_05_staleAccountIsFlaggedOnceAndClosesOnANewBalance() {
        cardDebit("100.00", "10000.00", TODAY.minusDays(20).atTime(10, 0));
        cardDebit("75.00", null, TODAY.minusDays(1).atTime(10, 0));
        processing.processPending();

        check.run();
        check.run();

        List<Map<String, Object>> stale = items("BALANCE_STALE");
        assertThat(stale).singleElement().extracting(r -> r.get("status")).isEqualTo("OPEN");
        assertThat(account().balanceStatus()).isEqualTo(BalanceCheck.Status.STALE);

        cardDebit("25.00", "9900.00", TODAY.atTime(9, 0)); // 10,000 - 75 - 25
        processing.processPending();
        check.run();

        assertThat(items("BALANCE_STALE")).singleElement().extracting(r -> r.get("status")).isEqualTo("AUTO_CLOSED");
        AccountView after = account();
        assertThat(after.balanceStatus()).isEqualTo(BalanceCheck.Status.OK);
        assertThat(after.lastBalanceAt()).isEqualTo(TODAY.atTime(9, 0).atZone(IST).toInstant());
    }

    @Test
    void anAccountWithoutRecentTransactionsIsNotStale() {
        cardDebit("100.00", "10000.00", TODAY.minusDays(40).atTime(10, 0));
        cardDebit("60.00", null, TODAY.minusDays(30).atTime(10, 0));
        processing.processPending();

        check.run();

        assertThat(items("BALANCE_STALE")).isEmpty();
    }

    @Test
    void acknowledgingAGapAnswersIt() {
        cardDebit("100.00", "10000.00", TODAY.minusDays(3).atTime(10, 0));
        cardDebit("450.00", "9000.00", TODAY.minusDays(2).atTime(10, 0));
        processing.processPending();
        check.run();
        UUID id = (UUID) items("BALANCE_GAP").getFirst().get("id");

        HttpResponse<String> response = postJsonAuthenticated("/api/v1/review/" + id + "/resolve",
                "{\"resolution\":{\"action\":\"ACK\"}}");
        check.run();

        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        assertThat(items("BALANCE_GAP")).singleElement().extracting(r -> r.get("status")).isEqualTo("RESOLVED");
    }

    @Test
    void AC_035_06_creditCardsAreNeverChecked() {
        String body = "Spent INR 450.00 \nusing Axis Bank Credit Card no. XX" + last4 + " on "
                + TODAY.minusDays(20).format(DateTimeFormatter.ofPattern("dd-MM-yy")) + " 15:49:48 IST at \nSHOP " + tag
                + ". \nAvl limit: INR 90000.00. Not you? SMS BLOCK " + last4 + " to +919000000000.";
        sms(body, TODAY.minusDays(20).atTime(15, 50));
        sms(body.replace("450.00", "120.00").replace(TODAY.minusDays(20).format(DateTimeFormatter.ofPattern("dd-MM-yy")),
                TODAY.minusDays(1).format(DateTimeFormatter.ofPattern("dd-MM-yy"))), TODAY.minusDays(1).atTime(15, 50));
        processing.processPending();

        check.run();

        AccountView card = account();
        assertThat(card.type().name()).isEqualTo("CREDIT_CARD");
        assertThat(card.balanceStatus()).isNull();
        assertThat(items("BALANCE_GAP")).isEmpty();
        assertThat(items("BALANCE_STALE")).isEmpty();
    }

    // --- helpers --------------------------------------------------------------------------------------------

    private void cardDebit(String amount, String balance, LocalDateTime at) {
        String body = "INR " + amount + " debited from A/c no. XX20" + last4 + " on SHOP " + tag + "  "
                + at.format(DateTimeFormatter.ofPattern("dd-MM-yyyy HH:mm:ss")) + " IST."
                + (balance == null ? "" : " Avl bal: INR " + balance + ".")
                + " Not you? SMS BLOCKCARD XX8820 to +919000000000 - Axis Bank";
        sms(body, at.plusMinutes(1));
    }

    private void sms(String body, LocalDateTime receivedAt) {
        long ms = receivedAt.atZone(IST).toInstant().toEpochMilli();
        String sender = "AX-AXISBK-S";
        jdbc.update("INSERT INTO raw_message (id, source, sender, body, received_at, status) VALUES (?, 'SMS', ?, ?, ?, 'NEW')",
                SmsId.of(sender, body, ms), sender, body, new Timestamp(ms));
    }

    private AccountView account() {
        return accounts.list().stream().filter(a -> a.last4().equals(last4) && a.bank().name().equals("AXIS"))
                .findFirst().orElseThrow();
    }

    private List<Map<String, Object>> items(String type) {
        return jdbc.queryForList("SELECT id, status, payload::text AS payload FROM review_item WHERE type = ? "
                + "AND payload->>'accountId' = ?", type, account().id().toString());
    }
}
