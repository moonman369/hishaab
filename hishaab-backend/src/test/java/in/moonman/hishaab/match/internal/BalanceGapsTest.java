package in.moonman.hishaab.match.internal;

import static org.assertj.core.api.Assertions.assertThat;

import in.moonman.hishaab.match.internal.BalanceGaps.Gap;
import in.moonman.hishaab.match.internal.BalanceGaps.Row;
import in.moonman.hishaab.shared.Direction;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** SPEC-035 R-035-2, pure. */
class BalanceGapsTest {

    private static final Instant T0 = Instant.parse("2026-11-10T04:30:00Z");
    private int minute;

    private Row dr(long rupees, Long balanceRupees) {
        return row(rupees, Direction.DR, balanceRupees);
    }

    private Row cr(long rupees, Long balanceRupees) {
        return row(rupees, Direction.CR, balanceRupees);
    }

    private Row row(long rupees, Direction d, Long balanceRupees) {
        return new Row(UUID.randomUUID(), "raw-" + minute, rupees * 100, d, T0.plusSeconds(60L * minute++),
                balanceRupees == null ? null : balanceRupees * 100);
    }

    @Test
    void AC_035_01_balancesThatAddUpAreNoGap() {
        assertThat(BalanceGaps.find(List.of(dr(100, 10_000L), dr(450, 9_550L)))).isEmpty();
    }

    @Test
    void AC_035_02_missingMoneyIsAGapWithExpectedAndActual() {
        Row a = dr(100, 10_000L);
        Row b = dr(450, 9_000L);

        List<Gap> gaps = BalanceGaps.find(List.of(a, b));

        assertThat(gaps).hasSize(1);
        assertThat(gaps.getFirst().from()).isEqualTo(a);
        assertThat(gaps.getFirst().to()).isEqualTo(b);
        assertThat(gaps.getFirst().expectedPaise()).isEqualTo(955_000L);
        assertThat(gaps.getFirst().actualPaise()).isEqualTo(900_000L);
    }

    @Test
    void AC_035_03_theMissingDebitInBetweenClosesTheGap() {
        assertThat(BalanceGaps.find(List.of(dr(100, 10_000L), dr(550, null), dr(450, 9_000L)))).isEmpty();
    }

    @Test
    void creditsAddAndRowsBeforeTheFirstBalanceAreIgnored() {
        assertThat(BalanceGaps.find(List.of(dr(70, null), cr(5, null), dr(100, 10_000L), cr(2_000, null),
                dr(500, 11_500L)))).isEmpty();
    }

    @Test
    void eachPairIsCheckedFromWhatTheBankPrinted() {
        // one misread balance makes two gaps (into it and out of it), not every later pair
        List<Gap> gaps = BalanceGaps.find(List.of(dr(100, 10_000L), dr(100, 8_000L), dr(100, 9_800L),
                dr(100, 9_700L)));

        assertThat(gaps).extracting(Gap::expectedPaise).containsExactly(990_000L, 790_000L);
    }
}
