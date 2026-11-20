package in.moonman.hishaab.invest.internal;

import in.moonman.hishaab.invest.InvestmentService.Frequency;
import in.moonman.hishaab.shared.ApiException;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import org.springframework.http.HttpStatus;

/** SPEC-045 R-045-1/2: validating a schedule and turning it into due dates. Pure. */
final class ScheduleGenerator {

    /** Upper bound on generated dates per call (a 30-year daily schedule is ~11k; anything bigger is a mistake). */
    private static final int MAX_DATES = 20_000;

    record Schedule(Frequency frequency, Integer intervalN, Integer scheduleDay, LocalDate startDate,
                    LocalDate endDate) {
    }

    private ScheduleGenerator() {
    }

    /** R-045-1. @throws ApiException 400 INVALID_SCHEDULE */
    static void validate(Schedule s) {
        if (s.frequency() == null || s.startDate() == null) {
            throw invalid("frequency and startDate are required");
        }
        if (s.endDate() != null && s.endDate().isBefore(s.startDate())) {
            throw invalid("endDate must not be before startDate");
        }
        if (s.scheduleDay() != null && (s.scheduleDay() < 1 || s.scheduleDay() > 31)) {
            throw invalid("scheduleDay must be 1-31");
        }
        switch (s.frequency()) {
            case EVERY_N_DAYS, EVERY_N_MONTHS -> {
                if (s.intervalN() == null || s.intervalN() < 1 || s.intervalN() > 3650) {
                    throw invalid(s.frequency() + " needs intervalN between 1 and 3650");
                }
            }
            case ONE_TIME -> {
                if (s.endDate() != null) {
                    throw invalid("ONE_TIME cannot have an endDate");
                }
            }
            default -> { }
        }
    }

    /** R-045-2: due dates in {@code [from, to]} (inclusive), never before {@code startDate}, never after {@code endDate}. */
    static List<LocalDate> dueDates(Schedule s, LocalDate from, LocalDate to) {
        List<LocalDate> out = new ArrayList<>();
        LocalDate upper = s.endDate() != null && s.endDate().isBefore(to) ? s.endDate() : to;
        for (LocalDate d : (Iterable<LocalDate>) () -> new DateIterator(s)) {
            if (d.isAfter(upper) || out.size() >= MAX_DATES) {
                break;
            }
            if (!d.isBefore(from)) {
                out.add(d);
            }
        }
        return out;
    }

    /** The first {@code n} due dates on or after {@code from}. */
    static List<LocalDate> next(Schedule s, LocalDate from, int n) {
        List<LocalDate> out = new ArrayList<>();
        for (LocalDate d : (Iterable<LocalDate>) () -> new DateIterator(s)) {
            if ((s.endDate() != null && d.isAfter(s.endDate())) || out.size() >= n) {
                break;
            }
            if (!d.isBefore(from)) {
                out.add(d);
            }
        }
        return out;
    }

    private static final class DateIterator implements java.util.Iterator<LocalDate> {
        private final Schedule s;
        private long k;
        private LocalDate next;

        DateIterator(Schedule s) {
            this.s = s;
            advance();
        }

        private void advance() {
            while (true) {
                LocalDate candidate = at(k++);
                if (candidate == null) {
                    next = null;
                    return;
                }
                if (!candidate.isBefore(s.startDate())) { // the first instalment is the first date >= startDate
                    next = candidate;
                    return;
                }
            }
        }

        private LocalDate at(long i) {
            return switch (s.frequency()) {
                case ONE_TIME -> i == 0 ? s.startDate() : null;
                case EVERY_N_DAYS -> s.startDate().plusDays(i * s.intervalN());
                case MONTHLY -> monthBased(i, 1);
                case QUARTERLY -> monthBased(i, 3);
                case YEARLY -> monthBased(i, 12);
                case EVERY_N_MONTHS -> monthBased(i, s.intervalN());
            };
        }

        /** Period i starts in startDate's month + i·step; the day is min(scheduleDay, month length). */
        private LocalDate monthBased(long i, int step) {
            int day = s.scheduleDay() != null ? s.scheduleDay() : s.startDate().getDayOfMonth();
            YearMonth ym = YearMonth.from(s.startDate()).plusMonths(i * step);
            return ym.atDay(Math.min(day, ym.lengthOfMonth()));
        }

        @Override
        public boolean hasNext() {
            return next != null;
        }

        @Override
        public LocalDate next() {
            LocalDate current = next;
            advance();
            return current;
        }
    }

    private static ApiException invalid(String detail) {
        return new ApiException(HttpStatus.BAD_REQUEST, "INVALID_SCHEDULE", detail);
    }
}
