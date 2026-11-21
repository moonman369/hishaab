package in.moonman.hishaab.query;

import static org.assertj.core.api.Assertions.assertThat;

import in.moonman.hishaab.ingest.ProcessingService;
import in.moonman.hishaab.ingest.SmsId;
import in.moonman.hishaab.match.AccountService;
import in.moonman.hishaab.parse.ParsedMessage.AccountType;
import in.moonman.hishaab.parse.ParsedMessage.Bank;
import in.moonman.hishaab.support.IntegrationTest;
import java.net.http.HttpResponse;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

/**
 * SPEC-040 through the API. Seeds one fresh Axis savings account with 500 transactions (ties in time, amount and
 * merchant on purpose) plus 10 hidden ones; every list call filters on that account, so other tests' data in
 * the shared database cannot interfere. Synthetic names only (HLD D-25).
 */
class TransactionQueryIT extends IntegrationTest {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final Instant BASE = Instant.parse("2026-10-01T04:30:00Z");
    private static final List<String> SORTS = List.of("time_desc", "time_asc", "amount_desc", "amount_asc",
            "merchant_asc");

    private static UUID account;
    private static UUID merchantAlpha;
    private static UUID category;
    private static UUID parentCategory;
    private static String tag;

    @Autowired
    AccountService accounts;

    @Autowired
    ProcessingService processing;

    @BeforeEach
    void seedOnce() {
        if (account != null) {
            return;
        }
        tag = UUID.randomUUID().toString().substring(0, 6).toUpperCase(Locale.ROOT);
        account = freshAccount();
        parentCategory = UUID.randomUUID();
        category = UUID.randomUUID();
        jdbc.update("INSERT INTO category (id, name) VALUES (?, ?)", parentCategory, "Food " + tag);
        jdbc.update("INSERT INTO category (id, name, parent_id) VALUES (?, ?, ?)", category, "Groceries", parentCategory);
        List<UUID> merchants = new ArrayList<>();
        for (String name : List.of("Alpha", "alpha", "Beta", "Gamma", "Delta")) {
            UUID id = UUID.randomUUID();
            jdbc.update("INSERT INTO merchant (id, name, type) VALUES (?, ?, 'MERCHANT')", id, "Q" + tag + " " + name);
            merchants.add(id);
        }
        merchantAlpha = merchants.getFirst();
        List<Object[]> rows = new ArrayList<>();
        for (int i = 0; i < 510; i++) {
            UUID merchant = i % 6 == 5 ? null : merchants.get(i % 5);
            rows.add(new Object[]{UUID.randomUUID(), 1_000L * (1 + i % 7), i % 4 == 0 ? "CR" : "DR",
                    Timestamp.from(BASE.plusSeconds(600L * (i / 3))), account, merchant,
                    i % 4 == 0 ? "INCOME" : "SPEND", i >= 500 ? "HIDDEN" : i % 10 == 0 ? "PENDING" : "CONFIRMED",
                    i % 25 == 0 ? category : null, i == 7 ? "birthday gift " + tag : null});
        }
        jdbc.batchUpdate("""
                INSERT INTO transaction (id, amount_paise, direction, txn_time, account_id, merchant_id, channel, kind,
                                         status, category_id, note)
                VALUES (?, ?, ?, ?, ?, ?, 'UPI', ?, ?, ?, ?)""", rows);
    }

    // --- AC-040-1 / R-040-2 --------------------------------------------------------------------------------

    @Test
    void AC_040_01_pagingReturnsEveryTransactionExactlyOnceInOrderForEachSort() {
        for (String sort : SORTS) {
            List<String> seen = new ArrayList<>();
            String cursor = null;
            int pages = 0;
            do {
                JsonNode page = list("accountId=" + account + "&sort=" + sort + "&limit=50"
                        + (cursor == null ? "" : "&cursor=" + cursor));
                page.path("items").values().forEach(i -> seen.add(i.path("id").asString()));
                cursor = page.path("nextCursor").isNull() || page.path("nextCursor").isMissingNode()
                        ? null : page.path("nextCursor").asString();
                pages++;
            } while (cursor != null && pages < 20);

            assertThat(seen).as(sort).hasSize(500);
            assertThat(new HashSet<>(seen)).as(sort).hasSize(500);
            assertThat(seen).as(sort).containsExactlyElementsOf(expectedOrder(sort));
        }
    }

    // --- AC-040-2, AC-040-3, filters -------------------------------------------

    @Test
    void AC_040_02_aCategoryIncludesItsSubcategories() {
        JsonNode page = list("accountId=" + account + "&categoryId=" + parentCategory + "&limit=200");

        assertThat(page.path("items").values()).hasSize(20) // i % 25 == 0 below 500, all in "Groceries"
                .allSatisfy(i -> {
                    assertThat(i.path("category").path("id").asString()).isEqualTo(category.toString());
                    assertThat(i.path("category").path("name").asString()).isEqualTo("Groceries");
                });
        assertThat(count("accountId=" + account + "&categoryId=" + category)).isEqualTo(20L);
    }

    @Test
    void AC_040_03_defaultStatusExcludesHidden() {
        assertThat(count("accountId=" + account)).isEqualTo(500L);
        assertThat(count("accountId=" + account + "&status=HIDDEN")).isEqualTo(10L);
        assertThat(count("accountId=" + account + "&status=CONFIRMED,PENDING,HIDDEN")).isEqualTo(510L);
    }

    @Test
    void filtersCombineInSql() {
        assertThat(count("accountId=" + account + "&direction=CR")).isEqualTo(125L);
        assertThat(count("accountId=" + account + "&kind=INCOME&kind=SPEND")).isEqualTo(500L);
        assertThat(count("accountId=" + account + "&minPaise=2000&maxPaise=3000"))
                .isEqualTo(jdbc.queryForObject("SELECT count(*) FROM transaction WHERE account_id = ? AND status <> 'HIDDEN' "
                        + "AND amount_paise BETWEEN 2000 AND 3000", Long.class, account));
        assertThat(count("accountId=" + account + "&merchantId=" + merchantAlpha))
                .isEqualTo(jdbc.queryForObject("SELECT count(*) FROM transaction WHERE merchant_id = ? AND status <> 'HIDDEN'",
                        Long.class, merchantAlpha));
        assertThat(count("accountId=" + account + "&q=" + "birthday%20gift")).isEqualTo(1L);
        assertThat(count("accountId=" + account + "&q=q" + tag.toLowerCase(Locale.ROOT) + "%20beta"))
                .isEqualTo(jdbc.queryForObject("""
                        SELECT count(*) FROM transaction t JOIN merchant m ON m.id = t.merchant_id
                        WHERE t.account_id = ? AND t.status <> 'HIDDEN' AND m.name = ?""", Long.class,
                        account, "Q" + tag + " Beta"));
        assertThat(count("accountId=" + account + "&categorySource=NONE")).isEqualTo(500L);
    }

    @Test
    void datesAreInclusiveIstDays() {
        // BASE is 2026-10-01 10:00 IST; rows every 10 minutes, three per slot: the first day has 14h of rows.
        long firstDay = jdbc.queryForObject("""
                SELECT count(*) FROM transaction WHERE account_id = ? AND status <> 'HIDDEN'
                  AND txn_time < '2026-10-01T18:30:00Z'""", Long.class, account);

        assertThat(count("accountId=" + account + "&from=2026-10-01&to=2026-10-01")).isEqualTo(firstDay);
        assertThat(count("accountId=" + account + "&from=2026-10-02")).isEqualTo(500 - firstDay);
    }

    @Test
    void badParametersAre400() {
        assertThat(code(getAuthenticated("/api/v1/transactions?limit=0"))).isEqualTo("VALIDATION_FAILED");
        assertThat(code(getAuthenticated("/api/v1/transactions?kind=GIFT"))).isEqualTo("VALIDATION_FAILED");
        assertThat(code(getAuthenticated("/api/v1/transactions?sort=random"))).isEqualTo("VALIDATION_FAILED");
        assertThat(code(getAuthenticated("/api/v1/transactions?from=17-11-2026"))).isEqualTo("VALIDATION_FAILED");
        assertThat(code(getAuthenticated("/api/v1/transactions?cursor=garbage"))).isEqualTo("INVALID_CURSOR");
    }

    // --- AC-040-4 ------------------------------------------------------------------------------------------

    @Test
    void AC_040_04_detailReturnsEveryEvidenceMessageWithItsRawBody() {
        String last4 = String.valueOf(3000 + ThreadLocalRandom.current().nextInt(999)); // not the seeded range
        ZonedDateTime at = ZonedDateTime.of(2026, 11, 12, 11, 35, 47, 0, IST);
        String body = "INR 553.44 debited from A/c no. XX20" + last4 + " on SHOP " + tag + "  "
                + at.format(DateTimeFormatter.ofPattern("dd-MM-yyyy HH:mm:ss")) + " IST. Avl bal: INR 7608.13."
                + " Not you? SMS BLOCKCARD XX8820 to +919000000000 - Axis Bank";
        long ms = at.plusMinutes(1).toInstant().toEpochMilli();
        String rawId = SmsId.of("AX-AXISBK-S", body, ms);
        jdbc.update("INSERT INTO raw_message (id, source, sender, body, received_at, status) VALUES (?, 'SMS', ?, ?, ?, 'NEW')",
                rawId, "AX-AXISBK-S", body, new Timestamp(ms));
        processing.processPending();
        UUID txnId = jdbc.queryForObject("""
                SELECT e.transaction_id FROM transaction_evidence e JOIN parsed_record p ON p.id = e.parsed_record_id
                WHERE p.raw_message_id = ?""", UUID.class, rawId);

        HttpResponse<String> response = getAuthenticated("/api/v1/transactions/" + txnId);

        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        JsonNode detail = json(response);
        assertThat(detail.path("transaction").path("amountPaise").asLong()).isEqualTo(55_344L);
        assertThat(detail.path("transaction").path("txnTime").asString()).isEqualTo("2026-11-12T11:35:47+05:30");
        assertThat(detail.path("transaction").path("sources").values()).extracting(JsonNode::asString)
                .containsExactly("SMS");
        assertThat(detail.path("evidence").values()).singleElement().satisfies(e -> {
            assertThat(e.path("body").asString()).isEqualTo(body);
            assertThat(e.path("sender").asString()).isEqualTo("AX-AXISBK-S");
            assertThat(e.path("source").asString()).isEqualTo("SMS");
            assertThat(e.path("templateId").asString()).isEqualTo("axis.sms.card_debit");
        });
        UUID own = accounts.find(Bank.AXIS, last4).orElseThrow().id();
        assertThat(count("accountId=" + own + "&source=SMS")).isEqualTo(1L);
        assertThat(count("accountId=" + own + "&source=EMAIL")).isZero();
        assertThat(code(getAuthenticated("/api/v1/transactions/" + UUID.randomUUID()), 404))
                .isEqualTo("TRANSACTION_NOT_FOUND");
    }

    // --- helpers --------------------------------------------------------------------------------------------

    private UUID freshAccount() {
        for (int attempt = 0; attempt < 50; attempt++) {
            String last4 = String.valueOf(5000 + ThreadLocalRandom.current().nextInt(999));
            AccountService.AccountRef ref = accounts.resolve(Bank.AXIS, last4, AccountType.SAVINGS).orElseThrow();
            if (ref.created()) {
                return ref.id();
            }
        }
        throw new IllegalStateException("no free account number");
    }

    /** The full order straight from SQL (no keyset, no limit): what paging must reproduce. */
    private List<String> expectedOrder(String sort) {
        String order = switch (sort) {
            case "time_desc" -> "t.txn_time DESC, t.id DESC";
            case "time_asc" -> "t.txn_time ASC, t.id ASC";
            case "amount_desc" -> "t.amount_paise DESC, t.id DESC";
            case "amount_asc" -> "t.amount_paise ASC, t.id ASC";
            default -> "lower(coalesce(m.name, '')) ASC, t.id ASC";
        };
        return jdbc.queryForList("SELECT t.id::text FROM transaction t LEFT JOIN merchant m ON m.id = t.merchant_id "
                + "WHERE t.account_id = ? AND t.status <> 'HIDDEN' ORDER BY " + order, String.class, account);
    }

    private JsonNode list(String query) {
        HttpResponse<String> response = getAuthenticated("/api/v1/transactions?" + query);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return json(response);
    }

    private long count(String query) {
        long total = 0;
        String cursor = null;
        do {
            JsonNode page = list(query + "&limit=200" + (cursor == null ? "" : "&cursor=" + cursor));
            total += page.path("items").size();
            JsonNode next = page.path("nextCursor");
            cursor = next.isNull() || next.isMissingNode() ? null : next.asString();
        } while (cursor != null);
        return total;
    }

    private static String code(HttpResponse<String> response) {
        return code(response, 400);
    }

    private static String code(HttpResponse<String> response, int status) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
        return json(response).path("code").asString();
    }
}
