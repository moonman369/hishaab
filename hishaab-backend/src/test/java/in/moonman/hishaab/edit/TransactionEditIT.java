package in.moonman.hishaab.edit;

import static org.assertj.core.api.Assertions.assertThat;

import in.moonman.hishaab.categorise.CategoryService;
import in.moonman.hishaab.categorise.CategoryService.CategoryInput;
import in.moonman.hishaab.ingest.ProcessingService;
import in.moonman.hishaab.ingest.SmsId;
import in.moonman.hishaab.match.OverrideService;
import in.moonman.hishaab.review.ReviewService;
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
 * SPEC-042 through the API and the real pipeline (synthetic SBI UPI debits, HLD D-25). Fresh SBI account per test
 * (60xx–69xx) and tagged payees, so edits and rules cannot reach other tests' transactions.
 */
class TransactionEditIT extends IntegrationTest {

    private static final AtomicInteger NEXT = new AtomicInteger(6000 + ThreadLocalRandom.current().nextInt(900));
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final LocalDateTime DAY = LocalDateTime.of(2026, 11, 12, 10, 0);

    @Autowired
    ProcessingService processing;

    @Autowired
    CategoryService categories;

    @Autowired
    OverrideService overrides;

    @Autowired
    ReviewService review;

    private String last4;
    private String tag;
    private int minute;

    @BeforeEach
    void setUp() {
        last4 = String.valueOf(NEXT.getAndIncrement());
        tag = UUID.randomUUID().toString().substring(0, 6).toUpperCase(Locale.ROOT);
        minute = 0;
    }

    // --- PATCH -----------------------------------------------------------------------------------------------

    @Test
    void AC_042_01_alwaysWithApplyPastUpdatesPastNonUserTransactionsOfThatMerchant() {
        String first = debit(100, "Corner Store " + tag);
        String mine = debit(101, "Corner Store " + tag);
        String past = debit(102, "Corner Store " + tag);
        processing.processPending();
        UUID own = category("Own " + tag);
        UUID groceries = category("Groceries " + tag);
        categories.setTransactionCategory(txnId(mine), own);

        HttpResponse<String> response = patch(txnId(first), "{\"categoryId\":\"" + groceries
                + "\",\"categoryScope\":\"ALWAYS\",\"applyPast\":true}");

        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        assertThat(txn(first)).containsEntry("category_id", groceries).containsEntry("category_source", "USER");
        assertThat(txn(past)).containsEntry("category_id", groceries).containsEntry("category_source", "RULE");
        assertThat(txn(mine)).containsEntry("category_id", own).containsEntry("category_source", "USER");
        assertThat(json(response).path("transaction").path("category").path("name").asString())
                .isEqualTo("Groceries " + tag);
    }

    @Test
    void patchValidatesEverythingOrChangesNothing() {
        String raw = debit(150, "Plain " + tag);
        processing.processPending();
        UUID id = txnId(raw);

        assertThat(code(patch(id, "{\"kind\":\"GIFT\"}"), 400)).isEqualTo("VALIDATION_FAILED");
        assertThat(code(patch(id, "{\"colour\":\"red\"}"), 400)).isEqualTo("VALIDATION_FAILED");
        assertThat(code(patch(id, "{\"note\":\"kept?\",\"applyPast\":true}"), 400)).isEqualTo("VALIDATION_FAILED");
        assertThat(code(patch(UUID.randomUUID(), "{\"note\":\"x\"}"), 404)).isEqualTo("TRANSACTION_NOT_FOUND");
        assertThat(txn(raw).get("note")).isNull(); // the failed request above rolled back
    }

    // --- split / merge ------------------------------------------------------------------------------------

    @Test
    void AC_042_02_splitMakesTwoPartsAndTotalsStayTheSame() {
        String raw = debit(1_000, "Bazaar " + tag);
        processing.processPending();
        long before = spent();
        UUID food = category("Food " + tag);

        HttpResponse<String> response = post("/api/v1/transactions/" + txnId(raw) + "/split",
                "{\"parts\":[{\"amountPaise\":60000,\"categoryId\":\"" + food + "\",\"note\":\"veg\"},"
                        + "{\"amountPaise\":40000}]}");

        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        assertThat(json(response).path("partIds").values()).hasSize(2);
        assertThat(txn(raw)).containsEntry("status", "HIDDEN");
        assertThat(parts(txnId(raw))).extracting(p -> p.get("amount_paise")).containsExactlyInAnyOrder(60_000L, 40_000L);
        assertThat(spent()).isEqualTo(before);

        JsonNode detail = json(getAuthenticated("/api/v1/transactions/" + txnId(raw)));
        assertThat(detail.path("parts").values()).extracting(p -> p.path("amountPaise").asLong())
                .containsExactly(60_000L, 40_000L);
        assertThat(detail.path("parts").get(0).path("category").path("id").asString()).isEqualTo(food.toString());
        assertThat(detail.path("parts").get(0).path("note").asString()).isEqualTo("veg");
        String partId = detail.path("parts").get(1).path("id").asString();
        JsonNode partDetail = json(getAuthenticated("/api/v1/transactions/" + partId));
        assertThat(partDetail.path("transaction").path("parentId").asString()).isEqualTo(txnId(raw).toString());
        assertThat(partDetail.path("evidence").values()).isEmpty();
        assertThat(detail.path("transaction").path("parentId").isNull()).isTrue();

        UUID part = (UUID) parts(txnId(raw)).getFirst().get("id");
        assertThat(code(patch(part, "{\"note\":\"x\"}"), 409)).isEqualTo("SPLIT_PART");
        assertThat(code(patch(txnId(raw), "{\"hidden\":false}"), 409)).isEqualTo("SPLIT_PARENT");
    }

    @Test
    void AC_042_03_partsThatDoNotAddUpAre400() {
        String raw = debit(1_000, "Bazaar " + tag);
        processing.processPending();

        HttpResponse<String> response = post("/api/v1/transactions/" + txnId(raw) + "/split",
                "{\"parts\":[{\"amountPaise\":60000},{\"amountPaise\":39900}]}");

        assertThat(code(response, 400)).isEqualTo("SPLIT_SUM_MISMATCH");
        assertThat(txn(raw)).containsEntry("status", "CONFIRMED");
        assertThat(parts(txnId(raw))).isEmpty();
    }

    @Test
    void AC_042_04_mergingDifferentAmountsIs409() {
        String a = debit(450, "Cafe " + tag);
        String b = debit(500, "Cafe " + tag);
        processing.processPending();

        HttpResponse<String> response = post("/api/v1/transactions/merge",
                "{\"ids\":[\"" + txnId(a) + "\",\"" + txnId(b) + "\"]}");

        assertThat(code(response, 409)).isEqualTo("MERGE_MISMATCH");
    }

    // --- R-042-1: everything survives a rebuild ------------------------------------------------------------

    @Test
    void editsSplitsMergesAndUnmergesSurviveARebuild() {
        String edited = debit(201, "Edited " + tag);
        String splitRaw = debit(1_000, "Split " + tag);
        String dupA = debit(300, "Twice " + tag);
        String dupB = debit(300, "Twice " + tag);
        String keepA = debit(400, "Apart " + tag);
        String keepB = debit(400, "Apart " + tag);
        processing.processPending();

        assertThat(patch(txnId(edited), "{\"kind\":\"TRANSFER\",\"note\":\"to my other bank\"}").statusCode()).isEqualTo(200);
        UUID food = category("Food " + tag);
        assertThat(post("/api/v1/transactions/" + txnId(splitRaw) + "/split", "{\"parts\":[{\"amountPaise\":70000,"
                + "\"categoryId\":\"" + food + "\"},{\"amountPaise\":30000,\"note\":\"tip\"}]}").statusCode()).isEqualTo(200);
        HttpResponse<String> merged = post("/api/v1/transactions/merge",
                "{\"ids\":[\"" + txnId(dupB) + "\",\"" + txnId(dupA) + "\"]}");
        assertThat(merged.statusCode()).as(merged.body()).isEqualTo(200);
        assertThat(txnId(dupA)).isEqualTo(txnId(dupB));
        assertThat(json(merged).path("evidence").values()).hasSize(2);
        // merge then take apart again: the later edit wins after a rebuild
        HttpResponse<String> joined = post("/api/v1/transactions/merge",
                "{\"ids\":[\"" + txnId(keepA) + "\",\"" + txnId(keepB) + "\"]}");
        String evidenceB = null;
        for (JsonNode e : json(joined).path("evidence")) {
            if (e.path("rawMessageId").asString().equals(keepB)) {
                evidenceB = e.path("evidenceId").asString();
            }
        }
        HttpResponse<String> apart = post("/api/v1/transactions/" + txnId(keepA) + "/unmerge",
                "{\"evidenceIds\":[\"" + evidenceB + "\"]}");
        assertThat(apart.statusCode()).as(apart.body()).isEqualTo(200);
        assertThat(txnId(keepA)).isNotEqualTo(txnId(keepB));

        processing.reprocessAll();

        assertThat(txn(edited)).containsEntry("kind", "TRANSFER").containsEntry("kind_source", "USER")
                .containsEntry("note", "to my other bank");
        assertThat(txn(splitRaw)).containsEntry("status", "HIDDEN");
        assertThat(parts(txnId(splitRaw))).extracting(p -> p.get("amount_paise")).containsExactlyInAnyOrder(70_000L, 30_000L);
        assertThat(parts(txnId(splitRaw))).anySatisfy(p -> assertThat(p).containsEntry("category_id", food)
                .containsEntry("category_source", "USER"));
        assertThat(txnId(dupA)).isEqualTo(txnId(dupB));
        assertThat(txnId(keepA)).isNotEqualTo(txnId(keepB));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM review_item WHERE type = 'ORPHAN_OVERRIDE' "
                + "AND raw_message_id IN (?, ?, ?, ?, ?, ?)", Integer.class, edited, splitRaw, dupA, dupB, keepA, keepB))
                .isZero();
    }

    // --- R-034-8 REAPPLY -------------------------------------------------------------------------------------

    @Test
    void anOrphanedEditCanBeReappliedToAnotherTransaction() {
        String lost = debit(250, "Lost " + tag);
        String target = debit(260, "Target " + tag);
        processing.processPending();
        UUID overrideId = overrides.record(txnId(lost), OverrideService.Field.NOTE, Map.of("note", "where did it go"));
        review.openOrphan(overrideId, lost, "NOTE", null, "NO_TRANSACTION_FOR_ANCHOR");
        UUID item = jdbc.queryForObject("SELECT id FROM review_item WHERE dedup_key = ?", UUID.class,
                "ORPHAN_OVERRIDE:" + overrideId);

        HttpResponse<String> response = post("/api/v1/review/" + item + "/resolve",
                "{\"resolution\":{\"action\":\"REAPPLY\",\"transactionId\":\"" + txnId(target) + "\"}}");

        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        assertThat(txn(target)).containsEntry("note", "where did it go");
        assertThat(jdbc.queryForObject("SELECT revoked_at IS NOT NULL FROM user_override WHERE id = ?", Boolean.class,
                overrideId)).isTrue();
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM user_override WHERE anchor_raw_message_id = ? AND field = 'NOTE'
                  AND revoked_at IS NULL""", Integer.class, target)).isEqualTo(1);
    }

    // --- helpers --------------------------------------------------------------------------------------------

    private UUID category(String name) {
        return categories.create(new CategoryInput(name, null, null, null)).id();
    }

    private String debit(long rupees, String payee) {
        LocalDateTime at = DAY.plusMinutes(minute++);
        String ref = "6" + String.format("%011d", ThreadLocalRandom.current().nextLong(100_000_000_000L));
        String body = "Dear UPI user A/C X" + last4 + " debited by " + rupees + ".0 on date "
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

    private List<Map<String, Object>> parts(UUID parent) {
        return jdbc.queryForList("SELECT * FROM transaction WHERE parent_txn_id = ? ORDER BY amount_paise DESC", parent);
    }

    private long spent() {
        UUID account = jdbc.queryForObject("SELECT id FROM account WHERE bank = 'SBI' AND last4 = ?", UUID.class, last4);
        return json(getAuthenticated("/api/v1/summary?from=2026-11-01&to=2026-11-30&accountId=" + account))
                .path("spentPaise").asLong();
    }

    private HttpResponse<String> patch(UUID id, String body) {
        return send(request("/api/v1/transactions/" + id).header("Authorization", basic(TEST_USER, TEST_PASSWORD))
                .header("Content-Type", "application/json")
                .method("PATCH", HttpRequest.BodyPublishers.ofString(body)).build());
    }

    private HttpResponse<String> post(String path, String body) {
        return postJsonAuthenticated(path, body);
    }

    private static String code(HttpResponse<String> response, int status) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
        return json(response).path("code").asString();
    }
}
