package in.moonman.hishaab.match.internal;

import static org.assertj.core.api.Assertions.assertThat;

import in.moonman.hishaab.match.Balances.AnchorSource;
import in.moonman.hishaab.match.internal.BalanceGaps.Row;
import in.moonman.hishaab.match.internal.JdbcBalances.Computed;
import in.moonman.hishaab.shared.Direction;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The current-balance rule without a database (Ayan, 2026-12-04). */
class BalancesComputeTest {

    private static final Instant T0 = Instant.parse("2026-11-10T04:30:00Z");

    private static Row row(int hour, String dir, long paise, Long printed) {
        return new Row(UUID.randomUUID(), null, paise, Direction.valueOf(dir), T0.plusSeconds(hour * 3600L), printed);
    }

    @Test
    void nothingKnownMeansNoBalance() {
        Computed c = JdbcBalances.compute(List.of(row(1, "DR", 100, null)), null, null);
        assertThat(c.amountPaise()).isNull();
        assertThat(c.source()).isNull();
    }

    @Test
    void theLastPrintedBalancePlusLaterFlows() {
        Computed c = JdbcBalances.compute(List.of(
                row(1, "DR", 100, 5_000L),
                row(2, "DR", 200, 9_000L),   // newest printed
                row(3, "DR", 300, null),
                row(4, "CR", 1_000, null)), null, null);
        assertThat(c.amountPaise()).isEqualTo(9_000 - 300 + 1_000);
        assertThat(c.source()).isEqualTo(AnchorSource.SMS);
        assertThat(c.anchorPaise()).isEqualTo(9_000);
        assertThat(c.asOf()).isEqualTo(T0.plusSeconds(4 * 3600L));
    }

    @Test
    void yourBalanceWinsWhenNewerOrTiedAndCountsOnlyLaterFlows() {
        List<Row> rows = List.of(row(1, "DR", 100, 5_000L), row(3, "DR", 300, null), row(5, "CR", 50, null));
        Computed newer = JdbcBalances.compute(rows, 20_000L, T0.plusSeconds(4 * 3600L));
        assertThat(newer.amountPaise()).isEqualTo(20_000 + 50);
        assertThat(newer.source()).isEqualTo(AnchorSource.USER);

        Computed tied = JdbcBalances.compute(rows, 7_000L, T0.plusSeconds(3600L));
        assertThat(tied.source()).isEqualTo(AnchorSource.USER);
        assertThat(tied.amountPaise()).isEqualTo(7_000 - 300 + 50);

        Computed older = JdbcBalances.compute(rows, 1L, T0);
        assertThat(older.source()).isEqualTo(AnchorSource.SMS);
        assertThat(older.amountPaise()).isEqualTo(5_000 - 300 + 50);
    }

    @Test
    void yourBalanceWithNothingAfterIsItself() {
        Computed c = JdbcBalances.compute(List.of(row(1, "DR", 100, null)), 4_200L, T0.plusSeconds(7200L));
        assertThat(c.amountPaise()).isEqualTo(4_200);
        assertThat(c.asOf()).isEqualTo(T0.plusSeconds(7200L));
    }
}
