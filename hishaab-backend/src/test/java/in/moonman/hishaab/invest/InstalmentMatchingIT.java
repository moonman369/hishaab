package in.moonman.hishaab.invest;

import static org.assertj.core.api.Assertions.assertThat;

import in.moonman.hishaab.ingest.ProcessingService;
import in.moonman.hishaab.ingest.SmsId;
import in.moonman.hishaab.match.AccountService;
import in.moonman.hishaab.parse.ParsedMessage.AccountType;
import in.moonman.hishaab.parse.ParsedMessage.Bank;
import in.moonman.hishaab.support.FixedClock;
import in.moonman.hishaab.support.IntegrationTest;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import tools.jackson.databind.JsonNode;

/**
 * SPEC-046 through the real pipeline, "today" fixed at 2026-11-18 (IST). Synthetic SBI / fund-house shapes and
 * fictional funds and folios (HLD D-25). Each test uses a fresh SBI account (78xx–79xx), a random amount, and only
 * its own investments are active, so tests cannot match each other's messages.
 */
@Import(FixedClock.class)
class InstalmentMatchingIT extends IntegrationTest {

    private static final AtomicInteger NEXT = new AtomicInteger(7800 + ThreadLocalRandom.current().nextInt(150));
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final LocalDate DUE = LocalDate.of(2026, 11, 17); // SCHEDULED on 11-18 (grace 3)

    @Autowired
    ProcessingService processing;

    @Autowired
    AccountService accounts;

    private String last4;
    private UUID account;
    private long rupees;
    private String tag;

    @BeforeEach
    void setUp() {
        deactivateAllInvestments();
        last4 = String.valueOf(NEXT.getAndIncrement());
        account = accounts.resolve(Bank.SBI, last4, AccountType.SAVINGS).orElseThrow().id();
        rupees = 1_000 + ThreadLocalRandom.current().nextInt(4_000);
        tag = UUID.randomUUID().toString().substring(0, 6).toUpperCase(Locale.ROOT);
    }

    @AfterEach
    void tearDown() {
        deactivateAllInvestments();
    }

    // --- AC-046-1..3 ---------------------------------------------------------------------------------------

    @Test
    void AC_046_01_bankDebitConfirmsTheInstalmentAndIsAnInvestment() {
        UUID sip = sip(rupees * 100, List.of());
        String debit = sbiDebit(rupees, DUE, "ICCL MUTUAL FUND " + tag);

        processing.processPending();

        assertThat(status(sip, DUE)).isEqualTo("CONFIRMED");
        Map<String, Object> t = txnOf(debit);
        assertThat(t).containsEntry("kind", "INVESTMENT").containsEntry("status", "CONFIRMED"); // out of spend (H-10)
        assertThat(evidence(sip, DUE)).containsExactly("BANK_DEBIT");
    }

    @Test
    void AC_046_02_allotmentConfirmsWithoutCreatingATransaction() {
        String folio = folio();
        UUID sip = sip(rupees * 100, List.of(folio));
        String allotment = allotment((rupees - 1) + ".95", folio, DUE);

        processing.processPending();

        assertThat(status(sip, DUE)).isEqualTo("CONFIRMED");
        assertThat(evidence(sip, DUE)).containsExactly("AMC_CONFIRMATION");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM transaction_evidence e JOIN parsed_record p ON p.id = e.parsed_record_id
                WHERE p.raw_message_id = ?""", Integer.class, allotment)).isZero();
    }

    @Test
    void AC_046_03_debitAndAllotmentAreOneInstalmentTwoEvidenceRowsOneTransaction() {
        String folio = folio();
        // R-046-5: any one entry must occur; the allotment names the folio, the debit names the clearing house.
        UUID sip = sip(rupees * 100, List.of(folio, "ICCL"));
        String allotment = allotment((rupees - 1) + ".95", folio, DUE);
        String debit = sbiDebit(rupees, DUE.plusDays(1), "ICCL MUTUAL FUND " + tag);

        processing.processPending();

        assertThat(status(sip, DUE)).isEqualTo("CONFIRMED");
        assertThat(evidence(sip, DUE)).containsExactly("AMC_CONFIRMATION", "BANK_DEBIT");
        assertThat(txnOf(debit)).containsEntry("kind", "INVESTMENT");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM transaction_evidence e JOIN parsed_record p ON p.id = e.parsed_record_id
                WHERE p.raw_message_id IN (?, ?)""", Integer.class, allotment, debit)).isEqualTo(1);
    }

    // --- AC-046-4/5: ambiguity -----------------------------------------------------------------------------

    @Test
    void AC_046_04_twoSameSipsMakeTheDebitAQuestionAndPickingOneConfirmsIt() {
        UUID a = sip(rupees * 100, List.of());
        UUID b = sip(rupees * 100, List.of());
        String debit = sbiDebit(rupees, DUE, "ICCL MUTUAL FUND " + tag);

        processing.processPending();

        assertThat(status(a, DUE)).isEqualTo("SCHEDULED");
        assertThat(status(b, DUE)).isEqualTo("SCHEDULED");
        assertThat(txnOf(debit)).containsEntry("status", "PENDING").containsEntry("kind", "SPEND");
        Map<String, Object> q = question("INSTALMENT_AMBIGUOUS", debit);
        assertThat(q).containsEntry("status", "OPEN");

        HttpResponse<String> answered = resolve((UUID) q.get("id"),
                "{\"action\":\"PICK\",\"instalmentId\":\"" + instalmentId(b, DUE) + "\"}");

        assertThat(answered.statusCode()).as(answered.body()).isEqualTo(200);
        assertThat(status(b, DUE)).isEqualTo("CONFIRMED");
        assertThat(status(a, DUE)).isEqualTo("SCHEDULED");
        assertThat(txnOf(debit)).containsEntry("status", "CONFIRMED").containsEntry("kind", "INVESTMENT");
    }

    @Test
    void AC_046_05_foliosSeparateTwoSameSips() {
        String folioA = folio();
        String folioB = folio();
        UUID a = sip(rupees * 100, List.of(folioA));
        UUID b = sip(rupees * 100, List.of(folioB));
        allotment((rupees - 1) + ".95", folioB, DUE);
        allotment((rupees - 1) + ".95", folioA, DUE.plusDays(1));

        processing.processPending();

        assertThat(evidence(a, DUE)).containsExactly("AMC_CONFIRMATION");
        assertThat(evidence(b, DUE)).containsExactly("AMC_CONFIRMATION");
        assertThat(status(a, DUE)).isEqualTo("CONFIRMED");
        assertThat(status(b, DUE)).isEqualTo("CONFIRMED");
    }

    // --- AC-046-6: "Create SIP schedule from this?" ---------------------------------------------------------

    @Test
    void AC_046_06_unmatchedSipLikeDebitSuggestsAScheduleAndCreatingItConfirms() {
        String debit = sbiDebit(rupees, DUE, "ICCL MUTUAL FUND " + tag);

        processing.processPending();

        assertThat(txnOf(debit)).containsEntry("status", "PENDING");
        Map<String, Object> q = question("SIP_SCHEDULE_SUGGESTION", debit);
        JsonNode suggestion = JSON.readTree((String) q.get("payload")).path("suggestion");
        assertThat(suggestion.path("amountPaise").asLong()).isEqualTo(rupees * 100);
        assertThat(suggestion.path("scheduleDay").asInt()).isEqualTo(17);
        assertThat(suggestion.path("accountId").asString()).isEqualTo(account.toString());

        HttpResponse<String> answered = resolve((UUID) q.get("id"),
                "{\"action\":\"CREATE_SCHEDULE\",\"name\":\"SIP " + tag + "\"}");

        assertThat(answered.statusCode()).as(answered.body()).isEqualTo(200);
        UUID created = jdbc.queryForObject("SELECT id FROM investment WHERE name = ?", UUID.class, "SIP " + tag);
        assertThat(status(created, DUE)).isEqualTo("CONFIRMED");
        assertThat(txnOf(debit)).containsEntry("kind", "INVESTMENT").containsEntry("status", "CONFIRMED");

        // R-046-11: after a rebuild the debit matches the schedule by itself; your answer is not an orphan.
        processing.reprocessAll();

        assertThat(status(created, DUE)).isEqualTo("CONFIRMED");
        assertThat(txnOf(debit)).containsEntry("kind", "INVESTMENT").containsEntry("status", "CONFIRMED");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM review_item r JOIN user_override o ON r.payload->>'overrideId' = o.id::text
                WHERE r.type = 'ORPHAN_OVERRIDE' AND o.review_item_id = ?""", Integer.class, q.get("id"))).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM investment WHERE name = ?", Integer.class, "SIP " + tag))
                .isEqualTo(1);
    }

    @Test
    void notAnInvestmentMakesItOrdinarySpend() {
        String debit = sbiDebit(rupees, DUE, "ICCL MUTUAL FUND " + tag);
        processing.processPending();
        Map<String, Object> q = question("SIP_SCHEDULE_SUGGESTION", debit);

        HttpResponse<String> answered = resolve((UUID) q.get("id"), "{\"action\":\"NOT_INVESTMENT\"}");

        assertThat(answered.statusCode()).as(answered.body()).isEqualTo(200);
        assertThat(txnOf(debit)).containsEntry("kind", "SPEND").containsEntry("kind_source", "USER")
                .containsEntry("status", "CONFIRMED");
    }

    @Test
    void anOrdinaryDebitWithoutInvestmentWordsIsLeftAlone() {
        String debit = sbiDebit(rupees, DUE, "Ravi Tea Corner " + tag);

        processing.processPending();

        assertThat(txnOf(debit)).containsEntry("status", "CONFIRMED").containsEntry("kind", "SPEND");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM review_item WHERE raw_message_id = ?", Integer.class, debit))
                .isZero();
    }

    // --- AC-046-7..9 ---------------------------------------------------------------------------------------

    @Test
    void AC_046_07_failedDebitThenASuccessfulRetry() {
        UUID sip = sip(rupees * 100, List.of());
        failed(rupees, DUE.minusDays(2));

        processing.processPending();
        assertThat(status(sip, DUE)).isEqualTo("FAILED");

        String retry = sbiDebit(rupees, DUE, "ICCL MUTUAL FUND " + tag);
        processing.processPending();

        assertThat(status(sip, DUE)).isEqualTo("CONFIRMED");
        assertThat(evidence(sip, DUE)).containsExactlyInAnyOrder("FAILED_DEBIT", "BANK_DEBIT");
        assertThat(txnOf(retry)).containsEntry("kind", "INVESTMENT");
    }

    @Test
    void AC_046_08_aStatusYouSetIsKeptButEvidenceIsAttached() {
        UUID sip = sip(rupees * 100, List.of());
        patchInstalment(instalmentId(sip, DUE), "{\"status\":\"SKIPPED\"}");
        String debit = sbiDebit(rupees, DUE, "ICCL MUTUAL FUND " + tag);

        processing.processPending();

        assertThat(status(sip, DUE)).isEqualTo("SKIPPED");
        assertThat(evidence(sip, DUE)).containsExactly("BANK_DEBIT");
        assertThat(txnOf(debit)).containsEntry("kind", "INVESTMENT");
    }

    @Test
    void AC_046_09_allotmentOutsideToleranceIsNotMatchedAndSuggestsASchedule() {
        String folio = folio();
        UUID sip = sip(rupees * 100, List.of(folio));
        String allotment = allotment((rupees * 98 / 100) + ".00", folio, DUE); // 2% short: beyond the 1% tolerance

        processing.processPending();

        assertThat(status(sip, DUE)).isEqualTo("SCHEDULED");
        assertThat(evidence(sip, DUE)).isEmpty();
        assertThat(question("SIP_SCHEDULE_SUGGESTION", allotment)).containsEntry("status", "OPEN");
    }

    // --- AC-046-10: rebuild ----------------------------------------------------------------------------------

    @Test
    void AC_046_10_rebuildGivesIdenticalStatusesAndEvidence() {
        String folio = folio();
        UUID withFolio = sip(rupees * 100, List.of(folio, "ICCL"));
        UUID twinA = sip(rupees * 100 + 50_000, List.of());
        UUID twinB = sip(rupees * 100 + 50_000, List.of());
        UUID failing = sip(rupees * 100 + 70_000, List.of());
        UUID skipped = sip(rupees * 100 + 90_000, List.of());
        patchInstalment(instalmentId(skipped, DUE), "{\"status\":\"SKIPPED\"}");

        allotment((rupees - 1) + ".95", folio, DUE);
        sbiDebit(rupees, DUE, "ICCL MUTUAL FUND " + tag);
        String twinDebit = sbiDebit(rupees + 500, DUE, "ICCL MUTUAL FUND " + tag);
        failed(rupees + 700, DUE.minusDays(1));
        sbiDebit(rupees + 900, DUE.plusDays(1), "ICCL MUTUAL FUND " + tag);
        processing.processPending();
        resolve((UUID) question("INSTALMENT_AMBIGUOUS", twinDebit).get("id"),
                "{\"action\":\"PICK\",\"instalmentId\":\"" + instalmentId(twinA, DUE) + "\"}");

        List<UUID> mine = List.of(withFolio, twinA, twinB, failing, skipped);
        List<Map<String, Object>> before = snapshot(mine);
        assertThat(before).extracting(r -> r.get("status")).containsExactly(
                "CONFIRMED", "CONFIRMED", "SCHEDULED", "FAILED", "SKIPPED");

        processing.reprocessAll();

        assertThat(snapshot(mine)).isEqualTo(before);
        assertThat(txnOf(twinDebit)).containsEntry("kind", "INVESTMENT").containsEntry("status", "CONFIRMED");
    }

    // --- helpers --------------------------------------------------------------------------------------------

    private void deactivateAllInvestments() {
        jdbc.update("UPDATE investment SET active = false WHERE active");
    }

    private UUID sip(long paise, List<String> matchText) {
        Map<String, Object> body = new HashMap<>();
        body.put("name", "SIP " + tag + " " + UUID.randomUUID().toString().substring(0, 4));
        body.put("type", "SIP");
        body.put("amountPaise", paise);
        body.put("accountId", account.toString());
        body.put("frequency", "MONTHLY");
        body.put("scheduleDay", DUE.getDayOfMonth());
        body.put("startDate", DUE.toString());
        body.put("matchText", matchText);
        HttpResponse<String> response = postJsonAuthenticated("/api/v1/investments", JSON.writeValueAsString(body));
        assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
        return UUID.fromString(json(response).path("investment").path("id").asString());
    }

    private static String folio() {
        return String.valueOf(7_000_000 + ThreadLocalRandom.current().nextInt(2_999_999));
    }

    private String sbiDebit(long amount, LocalDate date, String payee) {
        String ref = "6" + String.format("%011d", ThreadLocalRandom.current().nextLong(100_000_000_000L));
        return sms("VM-SBIUPI-S", "Dear UPI user A/C X" + last4 + " debited by " + amount + ".0 on date "
                + date.format(DateTimeFormatter.ofPattern("ddMMMyy", Locale.ENGLISH)) + " trf to " + payee
                + " Refno " + ref + ". If not u? call 1800000000. -SBI", date.atTime(10, 0));
    }

    private String allotment(String amount, String folio, LocalDate date) {
        return sms("JM-BETAMF-S", "Your Purchase of Rs." + amount + " for folio " + folio + "/38 in Beta Small Cap "
                + "Fund-Reg-Growth is processed at NAV 50.357 - Team Beta MF", date.atTime(11, 0));
    }

    private String failed(long amount, LocalDate date) {
        return sms("VM-SBIBNK-S", "Your SIP instalment of Rs." + amount + ".00 via NACH from A/c X" + last4
                + " failed due to insufficient funds. -SBI " + tag, date.atTime(9, 0));
    }

    private String sms(String sender, String body, LocalDateTime receivedAt) {
        long ms = receivedAt.atZone(IST).toInstant().toEpochMilli();
        String id = SmsId.of(sender, body, ms);
        jdbc.update("INSERT INTO raw_message (id, source, sender, body, received_at, status) VALUES (?, 'SMS', ?, ?, ?, 'NEW')",
                id, sender, body, new Timestamp(ms));
        return id;
    }

    private Map<String, Object> txnOf(String rawMessageId) {
        return jdbc.queryForMap("""
                SELECT t.* FROM transaction t JOIN transaction_evidence e ON e.transaction_id = t.id
                JOIN parsed_record p ON p.id = e.parsed_record_id WHERE p.raw_message_id = ?""", rawMessageId);
    }

    private Map<String, Object> question(String type, String rawMessageId) {
        return jdbc.queryForMap("SELECT id, status, payload::text AS payload FROM review_item "
                + "WHERE type = ? AND raw_message_id = ?", type, rawMessageId);
    }

    private HttpResponse<String> resolve(UUID id, String resolutionJson) {
        return postJsonAuthenticated("/api/v1/review/" + id + "/resolve", "{\"resolution\":" + resolutionJson + "}");
    }

    private void patchInstalment(UUID id, String body) {
        HttpResponse<String> response = send(request("/api/v1/instalments/" + id)
                .header("Authorization", basic(TEST_USER, TEST_PASSWORD)).header("Content-Type", "application/json")
                .method("PATCH", HttpRequest.BodyPublishers.ofString(body)).build());
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    }

    private UUID instalmentId(UUID investmentId, LocalDate due) {
        return jdbc.queryForObject("SELECT id FROM instalment WHERE investment_id = ? AND due_date = ?", UUID.class,
                investmentId, due);
    }

    private String status(UUID investmentId, LocalDate due) {
        return jdbc.queryForObject("SELECT status FROM instalment WHERE investment_id = ? AND due_date = ?",
                String.class, investmentId, due);
    }

    private List<String> evidence(UUID investmentId, LocalDate due) {
        return jdbc.queryForList("""
                SELECT e.kind FROM instalment_evidence e JOIN instalment i ON i.id = e.instalment_id
                WHERE i.investment_id = ? AND i.due_date = ? ORDER BY e.kind""", String.class, investmentId, due);
    }

    /** Per investment (in the given order): the instalment's status, source and evidence kinds. */
    private List<Map<String, Object>> snapshot(List<UUID> investments) {
        return investments.stream().map(id -> jdbc.queryForMap("""
                SELECT i.status, i.status_source,
                       ARRAY(SELECT e.kind FROM instalment_evidence e WHERE e.instalment_id = i.id ORDER BY e.kind)::text
                         AS kinds
                FROM instalment i WHERE i.investment_id = ? AND i.due_date = ?""", id, DUE)).toList();
    }
}
