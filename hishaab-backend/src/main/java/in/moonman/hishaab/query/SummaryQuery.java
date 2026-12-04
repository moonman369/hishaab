package in.moonman.hishaab.query;

import in.moonman.hishaab.query.TransactionQuery.Filter;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * SPEC-041: every total, computed in one place (HLD D-18). Dashboards, reports (SPEC-036) and chat (SPEC-070,
 * R-041-5) call this; nobody recomputes totals. Money is paise (H-1).
 *
 * <p>The definition of spend (R-041-1..4, H-10): {@code spentPaise} = confirmed {@code SPEND} debits minus the
 * confirmed refunds linked to them; {@code receivedPaise} = confirmed {@code INCOME} credits; transfers, card
 * payments, reversals, investments, pending and hidden transactions never count. Investments have their own
 * total; pending is shown separately.
 */
public interface SummaryQuery {

    enum GroupBy { CATEGORY, MERCHANT, ACCOUNT, DAY, WEEK, MONTH }

    enum SourceMode { SMS_ONLY, SMS_AND_EMAIL }

    /** @param key stable id of the group (category / merchant / account id, or the IST date bucket) */
    record Group(String key, String label, long spentPaise, long count) {
    }

    record Mail(String status, Instant lastFetchAt) {
    }

    /**
     * @param from     inclusive IST date actually used (the current month when none was given)
     * @param groups   only when {@code groupBy} was given; they always add up to {@code spentPaise} (AC-041-2)
     * @param lastScanAt when the last scan finished (SPEC-036), or null
     * @param inflowPaise every confirmed credit except your own money moving (TRANSFER, CC_PAYMENT); Ayan, 2026-12-04
     */
    record Summary(LocalDate from, LocalDate to, long spentPaise, long receivedPaise, long inflowPaise, long refundsPaise,
                   long investedPaise, long pendingPaise, long pendingCount, List<Group> groups, Instant lastSyncAt,
                   Instant lastScanAt, long openReviewCount, SourceMode sourceMode, Mail mail) {
    }

    /**
     * Same filters as the transaction list (SPEC-040) except {@code statuses}, which the definitions fix.
     * {@code investedPaise} from instalments honours only the dates and {@code accountIds}; investment
     * transactions not tied to an instalment honour every filter.
     *
     * @param groupBy null = no groups
     */
    Summary summary(Filter filter, GroupBy groupBy);
}
