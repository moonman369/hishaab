package in.moonman.hishaab.invest;

import static org.assertj.core.api.Assertions.assertThat;

import in.moonman.hishaab.ingest.ProcessingService;
import in.moonman.hishaab.match.AccountService;
import in.moonman.hishaab.parse.ParsedMessage.AccountType;
import in.moonman.hishaab.parse.ParsedMessage.Bank;
import in.moonman.hishaab.support.IntegrationTest;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import tools.jackson.databind.JsonNode;

/**
 * SPEC-045 through the API, with "today" fixed at 2026-11-18 (IST) so date rules are deterministic.
 * Investment names carry a random tag; instalment assertions only look at this test's investment.
 */
@Import(InvestmentIT.FixedClock.class)
class InvestmentIT extends IntegrationTest {

    static final LocalDate TODAY = LocalDate.of(2026, 11, 18);

    @Autowired
    InvestmentService investments;

    @Autowired
    AccountService accounts;

    @Autowired
    ProcessingService processing;

    /** SPEC-046 matches every message against active investments: leave none behind for other test classes. */
    @AfterEach
    void deactivateInvestments() {
        jdbc.update("UPDATE investment SET active = false WHERE active");
    }

    @Test
    void createReturnsTheInvestmentAndItsNextSixDueDates() {
        JsonNode created = create(monthly(20, "2026-11-20", 100_000));

        assertThat(created.path("investment").path("trackedFrom").asString()).isEqualTo("2026-11-20");
        assertThat(created.path("nextDueDates").values()).extracting(JsonNode::asString).containsExactly(
                "2026-11-20", "2026-12-20", "2027-01-20", "2027-02-20", "2027-03-20", "2027-04-20");
    }

    @Test
    void R_045_3_instalmentsAreStoredUpToTheHorizonAndNotForTheDistantPast() {
        UUID id = id(create(monthly(20, "2020-01-20", 100_000)));

        // tracked from today - backfill.days (31) = 2026-10-18; horizon today + 45 = 2027-01-02
        assertThat(dueDates(id)).containsExactly("2026-10-20", "2026-11-20", "2026-12-20");
        assertThat(statusOf(id, "2026-10-20")).isEqualTo("MISSED"); // 10-20 + 3 days grace < 11-18
        assertThat(statusOf(id, "2026-11-20")).isEqualTo("SCHEDULED");
    }

    @Test
    void AC_045_07_amountChangeOnlyRegeneratesFutureAutomaticInstalments() {
        UUID id = id(create(monthly(20, "2026-10-20", 100_000)));
        UUID december = instalmentId(id, "2026-12-20");
        patchInstalment(december, "{\"status\":\"SKIPPED\"}");

        HttpResponse<String> patched = send(request("/api/v1/investments/" + id)
                .header("Authorization", basic(TEST_USER, TEST_PASSWORD)).header("Content-Type", "application/json")
                .method("PATCH", HttpRequest.BodyPublishers.ofString("{\"amountPaise\":150000}")).build());
        assertThat(patched.statusCode()).as(patched.body()).isEqualTo(200);

        assertThat(expectedOf(id, "2026-10-20")).isEqualTo(100_000L); // past: kept
        assertThat(expectedOf(id, "2026-11-20")).isEqualTo(150_000L); // future AUTO: regenerated
        assertThat(expectedOf(id, "2026-12-20")).isEqualTo(100_000L); // you set it: untouched
        assertThat(statusOf(id, "2026-12-20")).isEqualTo("SKIPPED");
    }

    @Test
    void AC_045_09_missedOnlyAfterDueDatePlusGrace() {
        UUID id = id(create(Map.of("name", "One-off " + tag(), "type", "OTHER", "amountPaise", 50_000,
                "frequency", "ONE_TIME", "startDate", "2026-11-05")));
        jdbc.update("UPDATE instalment SET status = 'SCHEDULED' WHERE investment_id = ?", id);

        investments.refresh(LocalDate.of(2026, 11, 8));
        assertThat(statusOf(id, "2026-11-05")).isEqualTo("SCHEDULED");

        investments.refresh(LocalDate.of(2026, 11, 9));
        assertThat(statusOf(id, "2026-11-05")).isEqualTo("MISSED");
    }

    @Test
    void AC_045_08_aStatusYouSetSurvivesRebuildAndRevertRestoresTheAutomaticOne() {
        UUID id = id(create(monthly(20, "2026-10-20", 100_000)));
        UUID october = instalmentId(id, "2026-10-20");
        JsonNode marked = patchInstalment(october, "{\"status\":\"MARKED_PAID\",\"note\":\"paid by cheque\"}");
        assertThat(marked.path("statusSource").asString()).isEqualTo("USER");

        jdbc.update("UPDATE instalment SET status = 'MISSED', status_source = 'AUTO', note = NULL WHERE id = ?", october);
        processing.reprocessAll(); // rebuild: your status is re-applied by key (R-045-8)

        assertThat(statusOf(id, "2026-10-20")).isEqualTo("MARKED_PAID");
        assertThat(jdbc.queryForMap("SELECT status_source, note FROM instalment WHERE id = ?", october))
                .containsEntry("status_source", "USER").containsEntry("note", "paid by cheque");

        JsonNode reverted = patchInstalment(october, "{\"revert\":true}");
        assertThat(reverted.path("status").asString()).isEqualTo("MISSED"); // 10-20 + 3 < 11-18
        assertThat(reverted.path("statusSource").asString()).isEqualTo("AUTO");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM user_override WHERE instalment_key = ? AND revoked_at IS NULL",
                Integer.class, id + ":2026-10-20")).isZero();
    }

    @Test
    void R_045_10_aNoteAloneKeepsTheAutomaticStatus() {
        UUID id = id(create(monthly(20, "2026-11-20", 100_000)));
        UUID november = instalmentId(id, "2026-11-20");

        JsonNode noted = patchInstalment(november, "{\"note\":\"auto-debit set up\"}");

        assertThat(noted.path("status").asString()).isEqualTo("SCHEDULED");
        assertThat(noted.path("statusSource").asString()).isEqualTo("AUTO");
        assertThat(noted.path("note").asString()).isEqualTo("auto-debit set up");
    }

    @Test
    void AC_045_10_invalidInputIs400() {
        Map<String, Object> noInterval = Map.of("name", "Bad " + tag(), "type", "RD", "amountPaise", 1000,
                "frequency", "EVERY_N_DAYS", "startDate", "2026-11-01");
        Map<String, Object> oneTimeWithEnd = Map.of("name", "Bad " + tag(), "type", "FD", "amountPaise", 1000,
                "frequency", "ONE_TIME", "startDate", "2026-11-01", "endDate", "2026-12-01");
        Map<String, Object> unknownAccount = Map.of("name", "Bad " + tag(), "type", "SIP", "amountPaise", 1000,
                "frequency", "MONTHLY", "startDate", "2026-11-01", "accountId", UUID.randomUUID().toString());
        Map<String, Object> zeroAmount = Map.of("name", "Bad " + tag(), "type", "SIP", "amountPaise", 0,
                "frequency", "MONTHLY", "startDate", "2026-11-01");

        assertThat(code(post("/api/v1/investments", noInterval))).isEqualTo("INVALID_SCHEDULE");
        assertThat(code(post("/api/v1/investments", oneTimeWithEnd))).isEqualTo("INVALID_SCHEDULE");
        assertThat(code(post("/api/v1/investments", unknownAccount))).isEqualTo("ACCOUNT_NOT_FOUND");
        assertThat(code(post("/api/v1/investments", zeroAmount))).isEqualTo("VALIDATION_FAILED");
    }

    @Test
    void previewStoresNothing() {
        String name = "Preview " + tag();
        HttpResponse<String> response = post("/api/v1/investments/preview", Map.of("name", name, "type", "SIP",
                "amountPaise", 1000, "frequency", "QUARTERLY", "scheduleDay", 5, "startDate", "2026-11-05"));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(json(response).path("nextDueDates").get(0).asString()).isEqualTo("2027-02-05"); // 11-05 is past
        assertThat(jdbc.queryForObject("SELECT count(*) FROM investment WHERE name = ?", Integer.class, name)).isZero();
    }

    @Test
    void R_045_5_deactivatingDropsFutureAutomaticInstalmentsOnly() {
        UUID id = id(create(monthly(20, "2026-10-20", 100_000)));

        HttpResponse<String> response = send(request("/api/v1/investments/" + id)
                .header("Authorization", basic(TEST_USER, TEST_PASSWORD)).DELETE().build());

        assertThat(json(response).path("active").asBoolean()).isFalse();
        assertThat(dueDates(id)).containsExactly("2026-10-20"); // past instalment kept
        investments.refresh(TODAY);
        assertThat(dueDates(id)).containsExactly("2026-10-20"); // and nothing new is generated
    }

    @Test
    void listsAndFilters() {
        UUID id = id(create(monthly(20, "2026-10-20", 100_000)));

        JsonNode list = json(getAuthenticated("/api/v1/investments?active=true"));
        JsonNode missed = json(getAuthenticated("/api/v1/instalments?status=MISSED&from=2026-10-01&to=2026-10-31"));

        assertThat(list.values()).filteredOn(n -> n.path("id").asString().equals(id.toString())).singleElement()
                .satisfies(n -> {
                    assertThat(n.path("nextDueDate").asString()).isEqualTo("2026-11-20");
                    assertThat(n.path("lastStatus").asString()).isEqualTo("MISSED");
                });
        assertThat(missed.values()).extracting(n -> n.path("investmentId").asString()).contains(id.toString());
        assertThat(get("/api/v1/investments").statusCode()).isEqualTo(401);
    }

    @Test
    void R_030_6_anAccountMergeMovesInvestments() {
        String a = String.valueOf(9850 + ThreadLocalRandom.current().nextInt(100));
        String b = String.valueOf(9950 + ThreadLocalRandom.current().nextInt(49));
        UUID from = accounts.resolve(Bank.SBI, a, AccountType.SAVINGS).orElseThrow().id();
        UUID into = accounts.resolve(Bank.SBI, b, AccountType.SAVINGS).orElseThrow().id();
        Map<String, Object> body = new java.util.HashMap<>(monthly(20, "2026-11-20", 100_000));
        body.put("accountId", from.toString());
        UUID id = id(create(body));

        accounts.merge(from, into, AccountService.AliasKind.OTHER);

        assertThat(jdbc.queryForObject("SELECT account_id FROM investment WHERE id = ?", UUID.class, id)).isEqualTo(into);
    }

    // --- helpers -------------------------------------------------------------------------------------------

    private static String tag() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    private static Map<String, Object> monthly(int day, String start, long paise) {
        return Map.of("name", "SIP " + tag(), "type", "SIP", "amountPaise", paise, "frequency", "MONTHLY",
                "scheduleDay", day, "startDate", start, "matchText", List.of("folio 1234567"));
    }

    private JsonNode create(Map<String, Object> body) {
        HttpResponse<String> response = post("/api/v1/investments", body);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
        return json(response);
    }

    private HttpResponse<String> post(String path, Map<String, Object> body) {
        return postJsonAuthenticated(path, JSON.writeValueAsString(body));
    }

    private JsonNode patchInstalment(UUID id, String body) {
        HttpResponse<String> response = send(request("/api/v1/instalments/" + id)
                .header("Authorization", basic(TEST_USER, TEST_PASSWORD)).header("Content-Type", "application/json")
                .method("PATCH", HttpRequest.BodyPublishers.ofString(body)).build());
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return json(response);
    }

    private static UUID id(JsonNode created) {
        return UUID.fromString(created.path("investment").path("id").asString());
    }

    private static String code(HttpResponse<String> response) {
        assertThat(response.statusCode()).isEqualTo(400);
        return json(response).path("code").asString();
    }

    private List<String> dueDates(UUID investmentId) {
        return jdbc.queryForList("SELECT due_date::text FROM instalment WHERE investment_id = ? ORDER BY due_date",
                String.class, investmentId);
    }

    private UUID instalmentId(UUID investmentId, String due) {
        return jdbc.queryForObject("SELECT id FROM instalment WHERE investment_id = ? AND due_date = ?::date", UUID.class,
                investmentId, due);
    }

    private String statusOf(UUID investmentId, String due) {
        return jdbc.queryForObject("SELECT status FROM instalment WHERE investment_id = ? AND due_date = ?::date",
                String.class, investmentId, due);
    }

    private long expectedOf(UUID investmentId, String due) {
        return jdbc.queryForObject("SELECT expected_paise FROM instalment WHERE investment_id = ? AND due_date = ?::date",
                Long.class, investmentId, due);
    }

    @TestConfiguration
    static class FixedClock {
        @Bean
        @Primary
        Clock fixedClock() {
            return Clock.fixed(Instant.parse("2026-11-18T04:30:00Z"), ZoneOffset.UTC); // 10:00 IST
        }
    }
}
