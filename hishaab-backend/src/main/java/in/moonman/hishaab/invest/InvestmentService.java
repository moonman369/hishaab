package in.moonman.hishaab.invest;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Public API of the invest module (SPEC-045). Your schedule is the source of truth for instalments (R-045-10);
 * messages only add automatic confirmation on top (SPEC-046). Money is paise (H-1).
 */
public interface InvestmentService {

    enum InvestmentType { SIP, RD, FD, PPF, OTHER }

    enum Frequency { MONTHLY, QUARTERLY, YEARLY, EVERY_N_DAYS, EVERY_N_MONTHS, ONE_TIME }

    enum InstalmentStatus { SCHEDULED, CONFIRMED, MARKED_PAID, MISSED, SKIPPED, FAILED }

    /** Everything you enter. {@code scheduleDay} null = day of {@code startDate}; {@code accountId} null = any. */
    record InvestmentInput(String name, InvestmentType type, Long amountPaise, UUID accountId, Frequency frequency,
                           Integer intervalN, Integer scheduleDay, LocalDate startDate, LocalDate endDate,
                           LocalDate maturityDate, List<String> matchText, Integer graceDays) {
    }

    /** Partial update: null = unchanged. */
    record InvestmentPatch(String name, InvestmentType type, Long amountPaise, UUID accountId, Boolean clearAccount,
                           Frequency frequency, Integer intervalN, Integer scheduleDay, LocalDate startDate,
                           LocalDate endDate, Boolean clearEndDate, LocalDate maturityDate, List<String> matchText,
                           Integer graceDays) {
    }

    record InvestmentView(UUID id, String name, InvestmentType type, long amountPaise, UUID accountId,
                          Frequency frequency, Integer intervalN, Integer scheduleDay, LocalDate startDate,
                          LocalDate endDate, LocalDate maturityDate, LocalDate trackedFrom, List<String> matchText,
                          int graceDays, boolean active, LocalDate nextDueDate, InstalmentStatus lastStatus,
                          Instant createdAt) {
    }

    record InstalmentView(UUID id, UUID investmentId, String investmentName, LocalDate dueDate, long expectedPaise,
                          InstalmentStatus status, String statusSource, String note) {
    }

    /** @return the stored investment and its next 6 due dates */
    record Created(InvestmentView investment, List<LocalDate> nextDueDates) {
    }

    /** R-045-1: 400 {@code INVALID_SCHEDULE}; 400 {@code ACCOUNT_NOT_FOUND}. Generates instalments right away. */
    Created create(InvestmentInput input);

    /** The next 6 due dates for an unsaved schedule (the Add form's preview). Stores nothing. */
    List<LocalDate> preview(InvestmentInput input);

    List<InvestmentView> list(Boolean active);

    InvestmentView get(UUID id);

    /** R-045-4: regenerates only future SCHEDULED/AUTO instalments. */
    InvestmentView update(UUID id, InvestmentPatch patch);

    /** R-045-5. */
    InvestmentView deactivate(UUID id);

    List<InstalmentView> instalments(UUID investmentId, LocalDate from, LocalDate to);

    /** All investments' instalments, filtered (null = any). Upcoming / missed lists. */
    List<InstalmentView> instalments(Set<InstalmentStatus> statuses, LocalDate from, LocalDate to);

    /** R-045-6: your status (and/or note) → {@code status_source=USER} + an {@code INSTALMENT_STATUS} override. */
    InstalmentView setStatus(UUID instalmentId, InstalmentStatus status, String note);

    /** R-045-6: removes your status; the automatic one is recomputed. */
    InstalmentView revert(UUID instalmentId);

    /**
     * R-045-3 / R-045-7: stores instalments up to {@code today + investments.horizonDays} for active investments and
     * marks overdue automatic ones MISSED. Called after changes, daily, and by the scan (SPEC-036).
     */
    void refresh(LocalDate today);
}
