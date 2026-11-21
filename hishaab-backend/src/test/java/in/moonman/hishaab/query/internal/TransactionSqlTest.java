package in.moonman.hishaab.query.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import in.moonman.hishaab.query.TransactionQuery.Filter;
import in.moonman.hishaab.query.TransactionQuery.Sort;
import in.moonman.hishaab.shared.ApiException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** SPEC-040 query builder, pure. */
class TransactionSqlTest {

    private static Filter withStatuses(Set<String> statuses) {
        return new Filter(null, null, null, Set.of(), Set.of(), Set.of(), Set.of(), null, null, Set.of(), null,
                statuses, Set.of(), null);
    }

    @Test
    void AC_040_03_defaultStatusesExcludeHidden() {
        TransactionSql.Query q = TransactionSql.list(Filter.none(), Sort.TIME_DESC, 50, null);

        assertThat(q.sql()).contains("t.status IN (?, ?)");
        assertThat(q.args()).contains("CONFIRMED", "PENDING").doesNotContain("HIDDEN");
        assertThat(q.args().getLast()).isEqualTo(51); // one extra row tells whether there is a next page
    }

    @Test
    void R_040_02_eachSortOrdersByItsKeyThenId() {
        assertThat(TransactionSql.list(null, Sort.TIME_DESC, 10, null).sql())
                .endsWith("ORDER BY t.txn_time DESC, t.id DESC\nLIMIT ?");
        assertThat(TransactionSql.list(null, Sort.AMOUNT_ASC, 10, null).sql())
                .endsWith("ORDER BY t.amount_paise ASC, t.id ASC\nLIMIT ?");
        assertThat(TransactionSql.list(null, Sort.MERCHANT_ASC, 10, null).sql())
                .endsWith("ORDER BY lower(coalesce(m.name, '')) ASC, t.id ASC\nLIMIT ?");
    }

    @Test
    void R_040_02_cursorContinuesAfterTheLastRow() {
        UUID id = UUID.randomUUID();
        Instant t = Instant.parse("2026-11-17T16:12:00.123456Z");

        TransactionSql.Query desc = TransactionSql.list(null, Sort.TIME_DESC, 10,
                TransactionSql.cursorFor(Sort.TIME_DESC, t, 0, "", id));
        TransactionSql.Query asc = TransactionSql.list(null, Sort.AMOUNT_ASC, 10,
                TransactionSql.cursorFor(Sort.AMOUNT_ASC, t, 45_000, "", id));

        assertThat(desc.sql()).contains("(t.txn_time, t.id) < (?, ?)");
        assertThat(desc.args()).contains(OffsetDateTime.ofInstant(t, ZoneOffset.UTC), id); // microseconds kept
        assertThat(asc.sql()).contains("(t.amount_paise, t.id) > (?, ?)");
        assertThat(asc.args()).contains(45_000L, id);
    }

    @Test
    void cursorFromAnotherSortOrGarbageIsRejected() {
        String timeCursor = TransactionSql.cursorFor(Sort.TIME_DESC, Instant.now(), 0, "", UUID.randomUUID());

        assertCode(() -> TransactionSql.list(null, Sort.AMOUNT_DESC, 10, timeCursor), "INVALID_CURSOR");
        assertCode(() -> TransactionSql.list(null, Sort.TIME_DESC, 10, "not-a-cursor"), "INVALID_CURSOR");
    }

    @Test
    void badParametersAreValidationErrors() {
        assertCode(() -> TransactionSql.list(null, Sort.TIME_DESC, 0, null), "VALIDATION_FAILED");
        assertCode(() -> TransactionSql.list(null, Sort.TIME_DESC, 201, null), "VALIDATION_FAILED");
        assertCode(() -> TransactionSql.list(withStatuses(Set.of("DELETED")), Sort.TIME_DESC, 10, null),
                "VALIDATION_FAILED");
        Filter backwards = new Filter(LocalDate.of(2026, 11, 2), LocalDate.of(2026, 11, 1), null, Set.of(), Set.of(),
                Set.of(), Set.of(), null, null, Set.of(), null, Set.of(), Set.of(), null);
        assertCode(() -> TransactionSql.list(backwards, Sort.TIME_DESC, 10, null), "VALIDATION_FAILED");
    }

    @Test
    void datesAreInclusiveIstDays() {
        Filter day = new Filter(LocalDate.of(2026, 11, 11), LocalDate.of(2026, 11, 11), null, Set.of(), Set.of(),
                Set.of(), Set.of(), null, null, Set.of(), null, Set.of(), Set.of(), null);

        TransactionSql.Query q = TransactionSql.list(day, Sort.TIME_DESC, 10, null);

        assertThat(q.args()).contains(OffsetDateTime.parse("2026-11-10T18:30Z"), OffsetDateTime.parse("2026-11-11T18:30Z"));
        assertThat(q.sql()).contains("t.txn_time >= ?", "t.txn_time < ?");
    }

    @Test
    void textSearchEscapesWildcards() {
        Filter q = new Filter(null, null, null, Set.of(), Set.of(), Set.of(), Set.of(), null, null, Set.of(), null,
                Set.of(), Set.of(), " 50%_off ");

        assertThat(TransactionSql.list(q, Sort.TIME_DESC, 10, null).args()).contains("%50\\%\\_off%");
    }

    private static void assertCode(Runnable call, String code) {
        assertThatThrownBy(call::run).isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).code()).isEqualTo(code));
    }
}
