package in.moonman.hishaab.invest.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import in.moonman.hishaab.invest.InvestmentService.Frequency;
import in.moonman.hishaab.invest.internal.ScheduleGenerator.Schedule;
import in.moonman.hishaab.shared.ApiException;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

/** SPEC-045 R-045-1/2. */
class ScheduleGeneratorTest {

    private static final LocalDate FAR = LocalDate.of(2100, 1, 1);

    private static List<LocalDate> dates(Schedule s, int n) {
        return ScheduleGenerator.next(s, s.startDate(), n);
    }

    private static LocalDate d(String iso) {
        return LocalDate.parse(iso);
    }

    @Test
    void AC_045_01_monthlyOnThe31stFallsOnMonthEnd() {
        Schedule s = new Schedule(Frequency.MONTHLY, null, 31, d("2027-01-15"), null);

        assertThat(dates(s, 4)).containsExactly(d("2027-01-31"), d("2027-02-28"), d("2027-03-31"), d("2027-04-30"));
    }

    @Test
    void AC_045_01_leapYearFebruary() {
        Schedule s = new Schedule(Frequency.MONTHLY, null, 31, d("2028-01-15"), null);

        assertThat(dates(s, 2)).containsExactly(d("2028-01-31"), d("2028-02-29"));
    }

    @Test
    void AC_045_02_quarterly() {
        Schedule s = new Schedule(Frequency.QUARTERLY, null, 5, d("2026-11-05"), null);

        assertThat(dates(s, 3)).containsExactly(d("2026-11-05"), d("2027-02-05"), d("2027-05-05"));
    }

    @Test
    void AC_045_03_everyFortyFiveDays() {
        Schedule s = new Schedule(Frequency.EVERY_N_DAYS, 45, null, d("2026-01-01"), null);

        assertThat(dates(s, 3)).containsExactly(d("2026-01-01"), d("2026-02-15"), d("2026-04-01"));
    }

    @Test
    void AC_045_04_firstDateIsNeverBeforeStart() {
        Schedule s = new Schedule(Frequency.EVERY_N_MONTHS, 2, 10, d("2026-01-20"), null);

        assertThat(dates(s, 1)).containsExactly(d("2026-03-10"));
    }

    @Test
    void AC_045_05_oneTimeIsExactlyOneDate() {
        Schedule s = new Schedule(Frequency.ONE_TIME, null, null, d("2026-12-01"), null);

        assertThat(ScheduleGenerator.dueDates(s, d("2000-01-01"), FAR)).containsExactly(d("2026-12-01"));
    }

    @Test
    void AC_045_06_endDateIsInclusive() {
        Schedule s = new Schedule(Frequency.MONTHLY, null, 5, d("2026-11-05"), d("2027-03-05"));

        List<LocalDate> all = ScheduleGenerator.dueDates(s, d("2000-01-01"), FAR);

        assertThat(all).hasSize(5).last().isEqualTo(d("2027-03-05"));
    }

    @Test
    void yearlyOnLeapDayFallsOnFebruary28th() {
        Schedule s = new Schedule(Frequency.YEARLY, null, 29, d("2028-02-29"), null);

        assertThat(dates(s, 2)).containsExactly(d("2028-02-29"), d("2029-02-28"));
    }

    @Test
    void scheduleDayDefaultsToTheStartDay() {
        Schedule s = new Schedule(Frequency.MONTHLY, null, null, d("2026-11-07"), null);

        assertThat(dates(s, 2)).containsExactly(d("2026-11-07"), d("2026-12-07"));
    }

    @Test
    void dueDatesRespectsTheRange() {
        Schedule s = new Schedule(Frequency.MONTHLY, null, 5, d("2026-01-05"), null);

        assertThat(ScheduleGenerator.dueDates(s, d("2026-10-18"), d("2027-01-02")))
                .containsExactly(d("2026-11-05"), d("2026-12-05"));
    }

    @Test
    void AC_045_10_invalidSchedules() {
        assertInvalid(new Schedule(Frequency.EVERY_N_DAYS, null, null, d("2026-01-01"), null));
        assertInvalid(new Schedule(Frequency.EVERY_N_MONTHS, 0, 5, d("2026-01-01"), null));
        assertInvalid(new Schedule(Frequency.ONE_TIME, null, null, d("2026-01-01"), d("2026-02-01")));
        assertInvalid(new Schedule(Frequency.MONTHLY, null, 32, d("2026-01-01"), null));
        assertInvalid(new Schedule(Frequency.MONTHLY, null, 5, d("2026-02-01"), d("2026-01-01")));
        assertInvalid(new Schedule(null, null, 5, d("2026-02-01"), null));
    }

    private static void assertInvalid(Schedule s) {
        assertThatThrownBy(() -> ScheduleGenerator.validate(s))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).code()).isEqualTo("INVALID_SCHEDULE"));
    }
}
