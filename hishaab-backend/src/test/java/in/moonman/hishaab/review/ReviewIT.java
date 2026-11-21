package in.moonman.hishaab.review;

import static org.assertj.core.api.Assertions.assertThat;

import in.moonman.hishaab.ingest.ProcessingService;
import in.moonman.hishaab.ingest.SmsId;
import in.moonman.hishaab.review.ReviewEvents.ReviewStatusChanged;
import in.moonman.hishaab.review.ReviewService.OpenReview;
import in.moonman.hishaab.review.ReviewService.ReviewType;
import in.moonman.hishaab.shared.Ids;
import in.moonman.hishaab.support.IntegrationTest;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.context.event.EventListener;
import tools.jackson.databind.JsonNode;

/**
 * SPEC-033 through the HTTP API. Messages are synthetic Axis shapes (HLD D-25); each test uses its own account
 * number (8xxx) and amount so tests cannot interfere in the shared database.
 */
@Import(ReviewIT.Recorder.class)
class ReviewIT extends IntegrationTest {

    private static final AtomicInteger NEXT_ACCOUNT = new AtomicInteger(8000 + ThreadLocalRandom.current().nextInt(300));
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final LocalDateTime DAY = LocalDateTime.of(2026, 11, 16, 10, 0);

    @Autowired
    ProcessingService processing;

    @Autowired
    ReviewService review;

    @Autowired
    Recorder recorder;

    private String acct;
    private String amount;
    private String tag;

    @BeforeEach
    void setUp() {
        acct = String.valueOf(NEXT_ACCOUNT.getAndIncrement());
        amount = (1000 + ThreadLocalRandom.current().nextInt(90_000)) + ".00";
        tag = UUID.randomUUID().toString().replace("-", "").substring(0, 8).toUpperCase();
        recorder.changes.clear();
    }

    // --- AC-033-1 -------------------------------------------------------------------------------------

    @Test
    void AC_033_01_sameQuestionTwiceIsOneItem() {
        String key = "BALANCE_GAP:test:" + tag;
        OpenReview q = new OpenReview(ReviewType.BALANCE_GAP, key, Map.of("note", "test"), null, null);

        assertThat(review.open(q)).isTrue();
        assertThat(review.open(q)).isFalse();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM review_item WHERE dedup_key = ?", Integer.class, key))
                .isEqualTo(1);
    }

    // --- AC-033-2 / AC-033-3 (a PENDING transaction with two candidates) ------------------------------

    @Test
    void AC_033_02_mergeMovesEvidenceRemovesTheDuplicateAndConfirmsTheSurvivor() {
        Scenario s = pendingWithTwoCandidates();

        JsonNode answered = resolve(s.questionId, "{\"action\":\"MERGE\",\"into\":\"" + s.t1 + "\"}");

        assertThat(answered.path("status").asString()).isEqualTo("RESOLVED");
        assertThat(exists(s.pending)).isFalse();
        assertThat(txnStatus(s.t1)).isEqualTo("CONFIRMED");
        assertThat(jdbc.queryForList("SELECT match_method FROM transaction_evidence WHERE transaction_id = ?",
                String.class, s.t1)).containsExactlyInAnyOrder("MANUAL", "FIRST");
        assertThat(transactions()).hasSize(2);
        JsonNode override = override(s.questionId);
        assertThat(override.path("resolution").path("intoAnchorRawMessageId").asString()).isEqualTo(s.email1);
        assertThat(override.path("dedupKey").asString()).isEqualTo("AMBIGUOUS_MATCH:" + s.sms);
    }

    @Test
    void AC_033_03_keepSeparateConfirmsAll() {
        Scenario s = pendingWithTwoCandidates();

        resolve(s.questionId, "{\"action\":\"KEEP_SEPARATE\"}");

        assertThat(transactions()).hasSize(3).allSatisfy(t -> assertThat(t.get("status")).isEqualTo("CONFIRMED"));
    }

    // --- AC-033-4 ---------------------------------------------------------------------------------------

    @Test
    void AC_033_04_invalidAnswerIs400AndTheItemStaysOpen() {
        Scenario s = pendingWithTwoCandidates();

        HttpResponse<String> notACandidate = resolveCall(s.questionId,
                "{\"action\":\"MERGE\",\"into\":\"" + UUID.randomUUID() + "\"}");
        HttpResponse<String> unknownAction = resolveCall(s.questionId, "{\"action\":\"SPLIT\"}");
        HttpResponse<String> missing = send(request("/api/v1/review/" + s.questionId + "/resolve")
                .header("Authorization", basic(TEST_USER, TEST_PASSWORD)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{}")).build());

        assertThat(notACandidate.statusCode()).isEqualTo(400);
        assertThat(json(notACandidate).path("code").asString()).isEqualTo("INVALID_RESOLUTION");
        assertThat(json(unknownAction).path("code").asString()).isEqualTo("INVALID_RESOLUTION");
        assertThat(missing.statusCode()).isEqualTo(400);
        assertThat(review.get(s.questionId).status()).isEqualTo(ReviewService.ReviewStatus.OPEN);
        assertThat(exists(s.pending)).isTrue();
    }

    // --- EMAIL_ONLY answers (R-031-9, AC-031-8) ---------------------------------------------------------

    @Test
    void AC_031_08_addMakesTheEmailCountAndItsLaterSmsDoesNotDuplicate() {
        String email = email(creditEmail(at(0)), at(1));
        processing.processPending();
        UUID question = openItem(email, ReviewType.EMAIL_ONLY);

        resolve(question, "{\"action\":\"ADD\"}");

        List<Map<String, Object>> txns = transactions();
        assertThat(txns).hasSize(1);
        assertThat(txns.getFirst().get("status")).isEqualTo("CONFIRMED");

        sms(creditSms(at(10)), at(10).plusSeconds(5));
        processing.processPending();

        assertThat(transactions()).hasSize(1);
        assertThat(evidence()).containsExactlyInAnyOrder("MANUAL", "WINDOW");
    }

    @Test
    void emailOnlyLinkAttachesToTheChosenTransaction() {
        sms(creditSms(at(0)), at(0).plusSeconds(5));
        String email = email(creditEmail(at(300)), at(301)); // 5 h later: outside the window
        processing.processPending();
        UUID question = openItem(email, ReviewType.EMAIL_ONLY);
        UUID txn = (UUID) transactions().getFirst().get("id");

        resolve(question, "{\"action\":\"LINK\",\"transactionId\":\"" + txn + "\"}");

        assertThat(transactions()).hasSize(1);
        assertThat(evidence()).containsExactlyInAnyOrder("FIRST", "MANUAL");
    }

    @Test
    void emailOnlyIgnoreCanBeUndone() {
        String email = email(creditEmail(at(0)), at(1));
        processing.processPending();
        UUID question = openItem(email, ReviewType.EMAIL_ONLY);
        resolve(question, "{\"action\":\"IGNORE\"}");
        assertThat(transactions()).isEmpty();

        HttpResponse<String> reopened = post("/api/v1/review/" + question + "/reopen");

        assertThat(reopened.statusCode()).isEqualTo(200);
        assertThat(json(reopened).path("status").asString()).isEqualTo("OPEN");
        assertThat(jdbc.queryForObject("SELECT revoked_at IS NOT NULL FROM user_override WHERE review_item_id = ?",
                Boolean.class, question)).isTrue();
    }

    @Test
    void addCannotBeUndone() {
        String email = email(creditEmail(at(0)), at(1));
        processing.processPending();
        UUID question = openItem(email, ReviewType.EMAIL_ONLY);
        resolve(question, "{\"action\":\"ADD\"}");

        HttpResponse<String> reopened = post("/api/v1/review/" + question + "/reopen");

        assertThat(reopened.statusCode()).isEqualTo(409);
        assertThat(json(reopened).path("code").asString()).isEqualTo("UNDO_NOT_SUPPORTED");
    }

    // --- UNPARSED answers -------------------------------------------------------------------------------

    @Test
    void unparsedIgnoreAndUndo() {
        String sms = sms("INR " + amount + " debited from your account via NEFT to SOMEONE " + tag, at(0));
        processing.processPending();
        UUID question = openItem(sms, ReviewType.UNPARSED);

        resolve(question, "{\"action\":\"IGNORE\"}");
        assertThat(rawStatus(sms)).isEqualTo("IGNORED");

        post("/api/v1/review/" + question + "/reopen");
        assertThat(rawStatus(sms)).isEqualTo("CLASSIFIED");
        assertThat(review.get(question).status()).isEqualTo(ReviewService.ReviewStatus.OPEN);
    }

    @Test
    void unparsedManualFieldsBecomeATransactionThroughNormalMatching() {
        String sms = sms("Your FD no. X7788 is booked for INR " + amount + " for a tenure of 12M 0D " + tag, at(0));
        processing.processPending();
        UUID question = openItem(sms, ReviewType.UNPARSED);
        long paise = Math.round(Double.parseDouble(amount) * 100);

        resolve(question, "{\"action\":\"MANUAL\",\"fields\":{\"amountPaise\":" + paise + ",\"direction\":\"DR\","
                + "\"account\":{\"bank\":\"AXIS\",\"last4\":\"" + acct + "\"},\"counterparty\":\"Fixed deposit "
                + tag + "\",\"txnTime\":\"2026-11-16T10:00:00+05:30\"}}");

        assertThat(rawStatus(sms)).isEqualTo("PARSED");
        List<Map<String, Object>> txns = transactions();
        assertThat(txns).hasSize(1);
        assertThat(txns.getFirst().get("amount_paise")).isEqualTo(paise);
        assertThat(jdbc.queryForObject("SELECT parser FROM parsed_record WHERE raw_message_id = ?", String.class, sms))
                .isEqualTo("MANUAL");
        assertThat(override(question).path("resolution").path("fields").path("amountPaise").asLong()).isEqualTo(paise);
    }

    @Test
    void unparsedManualWithBadFieldsIs400() {
        String sms = sms("INR " + amount + " debited from your account via NEFT to OTHER " + tag, at(0));
        processing.processPending();
        UUID question = openItem(sms, ReviewType.UNPARSED);

        HttpResponse<String> response = resolveCall(question,
                "{\"action\":\"MANUAL\",\"fields\":{\"amountPaise\":-5,\"direction\":\"DR\"}}");

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(rawStatus(sms)).isEqualTo("CLASSIFIED");
    }

    // --- queue mechanics --------------------------------------------------------------------------------

    @Test
    void dismissThenReopenAndAnsweringAClosedItemIs409() {
        String sms = sms("INR " + amount + " debited from your account via NEFT to THIRD " + tag, at(0));
        processing.processPending();
        UUID question = openItem(sms, ReviewType.UNPARSED);

        assertThat(json(post("/api/v1/review/" + question + "/dismiss")).path("status").asString()).isEqualTo("DISMISSED");
        HttpResponse<String> late = resolveCall(question, "{\"action\":\"IGNORE\"}");
        assertThat(late.statusCode()).isEqualTo(409);
        assertThat(json(late).path("code").asString()).isEqualTo("REVIEW_NOT_OPEN");

        assertThat(json(post("/api/v1/review/" + question + "/reopen")).path("status").asString()).isEqualTo("OPEN");
    }

    @Test
    void typeWithoutAResolverYetCanOnlyBeDismissed() {
        String key = "LOW_CONFIDENCE:test:" + tag; // still no resolver (LLM parsing is a later spec)
        review.open(new OpenReview(ReviewType.LOW_CONFIDENCE, key, Map.of("note", "test"), null, null));
        UUID id = jdbc.queryForObject("SELECT id FROM review_item WHERE dedup_key = ?", UUID.class, key);

        HttpResponse<String> response = resolveCall(id, "{\"action\":\"ACK\"}");

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(json(response).path("code").asString()).isEqualTo("RESOLUTION_NOT_SUPPORTED");
        assertThat(post("/api/v1/review/" + id + "/dismiss").statusCode()).isEqualTo(200);
    }

    @Test
    void listFiltersAndCount() {
        String sms = sms("INR " + amount + " debited from your account via NEFT to FOURTH " + tag, at(0));
        processing.processPending();
        UUID question = openItem(sms, ReviewType.UNPARSED);

        JsonNode list = json(getAuthenticated("/api/v1/review?type=UNPARSED&status=OPEN&limit=500"));
        JsonNode count = json(getAuthenticated("/api/v1/review/count"));

        assertThat(list.values()).extracting(n -> n.path("id").asString()).contains(question.toString());
        assertThat(list.values()).allSatisfy(n -> assertThat(n.path("type").asString()).isEqualTo("UNPARSED"));
        assertThat(count.path("open").asLong()).isGreaterThanOrEqualTo(1);
        assertThat(get("/api/v1/review").statusCode()).isEqualTo(401);
    }

    @Test
    void R_033_5_statusChangesArePublished() {
        String sms = sms("INR " + amount + " debited from your account via NEFT to FIFTH " + tag, at(0));
        processing.processPending();
        UUID question = openItem(sms, ReviewType.UNPARSED);

        resolve(question, "{\"action\":\"IGNORE\"}");

        assertThat(recorder.changes).anySatisfy(e -> {
            assertThat(e.reviewItemId()).isEqualTo(question);
            assertThat(e.status()).isEqualTo(ReviewService.ReviewStatus.RESOLVED);
        });
    }

    // --- scenario + helpers -----------------------------------------------------------------------------

    private record Scenario(UUID t1, UUID t2, UUID pending, UUID questionId, String email1, String sms) {
    }

    /** Two emails answered "ADD" (T1, T2), then an SMS that could be either → PENDING + AMBIGUOUS_MATCH. */
    private Scenario pendingWithTwoCandidates() {
        String email1 = email(creditEmail(at(0)), at(1));
        String email2 = email(creditEmail(at(5)), at(6));
        processing.processPending();
        resolve(openItem(email1, ReviewType.EMAIL_ONLY), "{\"action\":\"ADD\"}");
        resolve(openItem(email2, ReviewType.EMAIL_ONLY), "{\"action\":\"ADD\"}");
        UUID t1 = txnWithEvidenceFrom(email1);
        UUID t2 = txnWithEvidenceFrom(email2);

        String sms = sms(creditSms(at(3)), at(3).plusSeconds(5));
        processing.processPending();
        UUID pending = txnWithEvidenceFrom(sms);
        assertThat(txnStatus(pending)).isEqualTo("PENDING");
        return new Scenario(t1, t2, pending, openItem(sms, ReviewType.AMBIGUOUS_MATCH), email1, sms);
    }

    private LocalDateTime at(int minutes) {
        return DAY.plusMinutes(minutes);
    }

    private String creditSms(LocalDateTime t) {
        return "INR " + amount + " credited to Axis Bank A/c XX" + acct + " on "
                + t.format(DateTimeFormatter.ofPattern("dd-MM-yy")) + " at "
                + t.format(DateTimeFormatter.ofPattern("HH:mm:ss")) + " IST. Ref: ACH-CR-" + tag
                + ".View bal: https://example.invalid/b/x";
    }

    private String creditEmail(LocalDateTime t) {
        return "Credit transaction alert for Axis Bank A/c\n\nWe wish to inform you that your A/c no. XX" + acct
                + " has been credited with INR " + amount + " on " + t.format(DateTimeFormatter.ofPattern("dd-MM-yyyy"))
                + " at " + t.format(DateTimeFormatter.ofPattern("HH:mm:ss")) + " IST by ACHCR" + tag + ".";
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

    private UUID openItem(String rawMessageId, ReviewType type) {
        return jdbc.queryForObject("SELECT id FROM review_item WHERE raw_message_id = ? AND type = ? AND status = 'OPEN'",
                UUID.class, rawMessageId, type.name());
    }

    private JsonNode resolve(UUID id, String resolutionJson) {
        HttpResponse<String> response = resolveCall(id, resolutionJson);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return json(response);
    }

    private HttpResponse<String> resolveCall(UUID id, String resolutionJson) {
        return postJsonAuthenticated("/api/v1/review/" + id + "/resolve", "{\"resolution\":" + resolutionJson + "}");
    }

    private HttpResponse<String> post(String path) {
        return send(request(path).header("Authorization", basic(TEST_USER, TEST_PASSWORD))
                .POST(HttpRequest.BodyPublishers.noBody()).build());
    }

    private JsonNode override(UUID reviewItemId) {
        return JSON.readTree(jdbc.queryForObject("SELECT value::text FROM user_override WHERE review_item_id = ? "
                + "AND field = 'REVIEW_ANSWER'", String.class, reviewItemId));
    }

    private UUID txnWithEvidenceFrom(String rawMessageId) {
        return jdbc.queryForObject("""
                SELECT e.transaction_id FROM transaction_evidence e JOIN parsed_record p ON p.id = e.parsed_record_id
                WHERE p.raw_message_id = ?""", UUID.class, rawMessageId);
    }

    private List<Map<String, Object>> transactions() {
        return jdbc.queryForList("SELECT t.* FROM transaction t JOIN account a ON a.id = t.account_id "
                + "WHERE a.bank = 'AXIS' AND a.last4 = ?", acct);
    }

    private List<String> evidence() {
        return jdbc.queryForList("""
                SELECT e.match_method FROM transaction_evidence e JOIN transaction t ON t.id = e.transaction_id
                JOIN account a ON a.id = t.account_id WHERE a.bank = 'AXIS' AND a.last4 = ?""", String.class, acct);
    }

    private String txnStatus(UUID id) {
        return jdbc.queryForObject("SELECT status FROM transaction WHERE id = ?", String.class, id);
    }

    private boolean exists(UUID id) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM transaction WHERE id = ?)",
                Boolean.class, id));
    }

    private String rawStatus(String id) {
        return jdbc.queryForObject("SELECT status FROM raw_message WHERE id = ?", String.class, id);
    }

    @TestConfiguration
    static class Recorder {
        final List<ReviewStatusChanged> changes = new CopyOnWriteArrayList<>();

        @EventListener
        void on(ReviewStatusChanged e) {
            changes.add(e);
        }
    }
}
