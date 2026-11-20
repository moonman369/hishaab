package in.moonman.hishaab.match;

import static org.assertj.core.api.Assertions.assertThat;

import in.moonman.hishaab.ingest.ProcessingService;
import in.moonman.hishaab.ingest.SmsId;
import in.moonman.hishaab.shared.Ids;
import in.moonman.hishaab.support.IntegrationTest;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Timestamp;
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
import tools.jackson.databind.JsonNode;

/**
 * SPEC-034: your answers and edits survive a rebuild. A rebuild reprocesses the whole (shared) test database, so
 * assertions only look at this test's own account (95xx–98xx) and messages. Synthetic shapes (HLD D-25).
 */
class RebuildIT extends IntegrationTest {

    private static final AtomicInteger NEXT = new AtomicInteger(9500 + ThreadLocalRandom.current().nextInt(300));
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final LocalDateTime DAY = LocalDateTime.of(2026, 11, 18, 10, 0);

    @Autowired
    ProcessingService processing;

    @Autowired
    OverrideService overrides;

    private String acct;
    private String card;
    private long rupees;
    private String tag;

    @BeforeEach
    void setUp() {
        acct = String.valueOf(NEXT.getAndIncrement());
        card = String.valueOf(NEXT.getAndIncrement());
        rupees = 2_000 + ThreadLocalRandom.current().nextInt(80_000);
        tag = UUID.randomUUID().toString().substring(0, 8).toUpperCase(Locale.ROOT);
    }

    // --- AC-034-2 -------------------------------------------------------------------------------------------

    @Test
    void AC_034_02_aMergeYouAnsweredIsStillMergedAfterRebuild() {
        String email1 = email(creditEmail(at(0)), at(1));
        String email2 = email(creditEmail(at(5)), at(6));
        processing.processPending();
        resolve(openItem(email1, "EMAIL_ONLY"), "{\"action\":\"ADD\"}");
        resolve(openItem(email2, "EMAIL_ONLY"), "{\"action\":\"ADD\"}");
        String sms = sms(creditSms(at(3)), at(10)); // uploaded after both emails, so rebuild order = original order
        processing.processPending();
        UUID t1 = txnOf(email1);
        resolve(openItem(sms, "AMBIGUOUS_MATCH"), "{\"action\":\"MERGE\",\"into\":\"" + t1 + "\"}");
        assertThat(transactions()).hasSize(2);

        JsonNode summary = rebuild();

        assertThat(summary.path("transactionsAfter").isNumber()).isTrue();
        assertThat(transactions()).hasSize(2);
        assertThat(txnOf(sms)).isEqualTo(txnOf(email1)); // SMS and email1 are still one transaction
        assertThat(txnOf(email2)).isNotEqualTo(txnOf(email1));
        assertThat(openCount(sms)).isZero();
        assertThat(jdbc.queryForObject("SELECT status FROM review_item WHERE raw_message_id = ? AND type = 'AMBIGUOUS_MATCH'",
                String.class, sms)).isEqualTo("RESOLVED");
    }

    // --- AC-034-1 mechanism (KIND answer, NOTE edit; CATEGORY arrives with SPEC-043) ----------------------

    @Test
    void AC_034_01_aKindYouChoseSurvivesRebuild() {
        String credit = sms(cardPaymentReceived(at(0)), at(0));
        processing.processPending();
        resolve(openItem(credit, "UNKNOWN_KIND"), "{\"kind\":\"INCOME\"}");

        rebuild();

        Map<String, Object> t = jdbc.queryForMap("SELECT kind, kind_source FROM transaction WHERE id = ?", txnOf(credit));
        assertThat(t.get("kind")).isEqualTo("INCOME");
        assertThat(t.get("kind_source")).isEqualTo("USER");
        assertThat(openCount(credit)).isZero();
    }

    @Test
    void AC_034_01_aNoteYouWroteSurvivesRebuild() {
        String debit = sms(upiDebit(ref(), at(0)), at(0));
        processing.processPending();
        UUID before = txnOf(debit);
        overrides.record(before, OverrideService.Field.NOTE, Map.of("note", "split with " + tag));

        rebuild();

        UUID after = txnOf(debit);
        assertThat(after).isNotEqualTo(before); // a genuinely new row
        assertThat(jdbc.queryForObject("SELECT note FROM transaction WHERE id = ?", String.class, after))
                .isEqualTo("split with " + tag);
    }

    // --- AC-034-3 -------------------------------------------------------------------------------------------

    @Test
    void AC_034_03_anAnswerWhoseQuestionNoLongerArisesBecomesOneOrphan() {
        String email = email(creditEmail(at(10)), at(11));
        processing.processPending();
        resolve(openItem(email, "EMAIL_ONLY"), "{\"action\":\"ADD\"}");
        // Its SMS shows up later but with an older timestamp: today it simply attaches to the added transaction...
        sms(creditSms(at(0)), at(2));
        processing.processPending();
        assertThat(transactions()).hasSize(1);

        // ...but a rebuild sees the SMS first, so the email attaches by itself and the question never comes back.
        JsonNode summary = rebuild();

        assertThat(transactions()).hasSize(1); // still no duplicate
        List<Map<String, Object>> orphans = jdbc.queryForList(
                "SELECT id, payload::text AS payload FROM review_item WHERE type = 'ORPHAN_OVERRIDE' AND status = 'OPEN' "
                        + "AND raw_message_id = ?", email);
        assertThat(orphans).hasSize(1);
        assertThat(summary.path("orphans").asLong()).isGreaterThanOrEqualTo(1);

        resolve((UUID) orphans.getFirst().get("id"), "{\"action\":\"DROP\"}");
        rebuild();

        assertThat(jdbc.queryForObject("SELECT count(*) FROM review_item WHERE type = 'ORPHAN_OVERRIDE' AND status = 'OPEN' "
                + "AND raw_message_id = ?", Integer.class, email)).isZero();
    }

    @Test
    void aWithdrawnAnswerMeansTheQuestionIsAskedAgain() {
        String email = email(creditEmail(at(0)), at(1));
        processing.processPending();
        UUID question = openItem(email, "EMAIL_ONLY");
        resolve(question, "{\"action\":\"ADD\"}");
        jdbc.update("UPDATE user_override SET revoked_at = now() WHERE review_item_id = ?", question);

        rebuild();

        assertThat(jdbc.queryForObject("SELECT status FROM review_item WHERE id = ?", String.class, question))
                .isEqualTo("OPEN");
        assertThat(transactions()).isEmpty();
    }

    // --- AC-034-4 -------------------------------------------------------------------------------------------

    @Test
    void AC_034_04_rebuildingUnchangedDataGivesTheSameTransactionsAndTotals() {
        String ref = ref();
        sms(upiDebit(ref, at(0)), at(0));
        sms(upiCredit(ref, at(30)), at(30));          // reversal pair
        sms(upiDebit(ref(), at(60)), at(60));
        sms(creditSms(at(90)), at(90));
        processing.processPending();
        List<Map<String, Object>> before = snapshot();

        rebuild();

        assertThat(snapshot()).isEqualTo(before);
    }

    // --- replay on a single reprocess, audit, auth ----------------------------------------------------------

    @Test
    void R_034_7_aManualAnswerIsReappliedWhenItsMessageIsReprocessed() {
        String sms = sms("Your FD no. X7788 is booked for INR " + rupees + " for 12M " + tag, at(0));
        processing.processPending();
        resolve(openItem(sms, "UNPARSED"), "{\"action\":\"MANUAL\",\"fields\":{\"amountPaise\":" + rupees * 100
                + ",\"direction\":\"DR\",\"account\":{\"bank\":\"AXIS\",\"last4\":\"" + acct + "\"}}}");

        processing.reprocess(sms);

        assertThat(jdbc.queryForObject("SELECT status FROM raw_message WHERE id = ?", String.class, sms)).isEqualTo("PARSED");
        assertThat(transactions()).hasSize(1);
    }

    @Test
    void R_034_5_yourChangesAreAudited() {
        String email = email(creditEmail(at(0)), at(1));
        processing.processPending();
        UUID question = openItem(email, "EMAIL_ONLY");
        resolve(question, "{\"action\":\"IGNORE\"}");

        assertThat(jdbc.queryForList("SELECT action FROM audit_log WHERE entity = 'review_item' AND entity_id = ?",
                String.class, question.toString())).contains("RESOLVE");
    }

    @Test
    void R_034_6_rebuildNeedsUserAuth() {
        HttpResponse<String> anonymous = send(request("/api/v1/admin/rebuild").POST(HttpRequest.BodyPublishers.noBody())
                .build());

        assertThat(anonymous.statusCode()).isEqualTo(401);
    }

    // --- helpers -------------------------------------------------------------------------------------------

    private JsonNode rebuild() {
        HttpResponse<String> response = send(request("/api/v1/admin/rebuild")
                .header("Authorization", basic(TEST_USER, TEST_PASSWORD))
                .POST(HttpRequest.BodyPublishers.noBody()).build());
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return json(response);
    }

    private List<Map<String, Object>> snapshot() {
        return jdbc.queryForList("""
                SELECT t.amount_paise, t.direction, t.kind, t.status, t.ref_no, t.txn_time, t.channel, t.merchant_id
                FROM transaction t JOIN account a ON a.id = t.account_id
                WHERE a.bank = 'AXIS' AND a.last4 = ? ORDER BY t.txn_time, t.direction""", acct);
    }

    private LocalDateTime at(int minutes) {
        return DAY.plusMinutes(minutes);
    }

    private String ref() {
        return "6" + String.format("%011d", ThreadLocalRandom.current().nextLong(100_000_000_000L));
    }

    private static String dmy2(LocalDateTime t) {
        return t.format(DateTimeFormatter.ofPattern("dd-MM-yy"));
    }

    private static String hms(LocalDateTime t) {
        return t.format(DateTimeFormatter.ofPattern("HH:mm:ss"));
    }

    private String upiDebit(String ref, LocalDateTime t) {
        return "INR " + rupees + ".00 debited\nA/c no. XX" + acct + "\n" + dmy2(t) + ", " + hms(t) + "\nUPI/P2M/" + ref
                + "/SHOP " + tag + "\nNot you? SMS BLOCKUPI Cust ID to 919000000000\nAxis Bank";
    }

    private String upiCredit(String ref, LocalDateTime t) {
        return upiDebit(ref, t).replace(" debited\n", " credited\n");
    }

    private String creditSms(LocalDateTime t) {
        return "INR " + rupees + ".00 credited to Axis Bank A/c XX" + acct + " on " + dmy2(t) + " at " + hms(t)
                + " IST. Ref: ACH-CR-" + tag + ".View bal: https://example.invalid/b/x";
    }

    private String creditEmail(LocalDateTime t) {
        return "Credit transaction alert for Axis Bank A/c\n\nWe wish to inform you that your A/c no. XX" + acct
                + " has been credited with INR " + rupees + ".00 on " + t.format(DateTimeFormatter.ofPattern("dd-MM-yyyy"))
                + " at " + hms(t) + " IST by ACHCR" + tag + ".";
    }

    private String cardPaymentReceived(LocalDateTime t) {
        return "Payment of INR " + rupees + ".00 has been received towards your Axis Bank Credit Card XX" + card + " on "
                + dmy2(t) + " - Axis Bank";
    }

    private String sms(String body, LocalDateTime receivedAt) {
        long ms = receivedAt.atZone(IST).toInstant().toEpochMilli();
        String id = SmsId.of("AX-AXISBK-S", body, ms);
        insertRaw(id, "SMS", "AX-AXISBK-S", body, ms);
        return id;
    }

    private String email(String body, LocalDateTime receivedAt) {
        String id = "gmail:" + Ids.newId();
        insertRaw(id, "EMAIL", "alerts@axis.bank.in", body, receivedAt.atZone(IST).toInstant().toEpochMilli());
        return id;
    }

    private void insertRaw(String id, String source, String sender, String body, long ms) {
        jdbc.update("INSERT INTO raw_message (id, source, sender, body, received_at, status) VALUES (?, ?, ?, ?, ?, 'NEW')",
                id, source, sender, body, new Timestamp(ms));
    }

    private UUID openItem(String rawMessageId, String type) {
        return jdbc.queryForObject("SELECT id FROM review_item WHERE raw_message_id = ? AND type = ? AND status = 'OPEN'",
                UUID.class, rawMessageId, type);
    }

    private int openCount(String rawMessageId) {
        return jdbc.queryForObject("SELECT count(*) FROM review_item WHERE raw_message_id = ? AND status = 'OPEN'",
                Integer.class, rawMessageId);
    }

    private void resolve(UUID id, String resolutionJson) {
        HttpResponse<String> response = postJsonAuthenticated("/api/v1/review/" + id + "/resolve",
                "{\"resolution\":" + resolutionJson + "}");
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    }

    private UUID txnOf(String rawMessageId) {
        return jdbc.queryForObject("""
                SELECT e.transaction_id FROM transaction_evidence e JOIN parsed_record p ON p.id = e.parsed_record_id
                WHERE p.raw_message_id = ?""", UUID.class, rawMessageId);
    }

    private List<Map<String, Object>> transactions() {
        return jdbc.queryForList("SELECT t.* FROM transaction t JOIN account a ON a.id = t.account_id "
                + "WHERE a.bank = 'AXIS' AND a.last4 = ?", acct);
    }
}
