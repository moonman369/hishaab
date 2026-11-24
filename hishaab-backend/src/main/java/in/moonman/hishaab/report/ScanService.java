package in.moonman.hishaab.report;

import in.moonman.hishaab.mail.MailScan.MailStatus;
import in.moonman.hishaab.mail.MailScan.SourceMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** SPEC-036: the daily scan. One at a time (R-036-3). */
public interface ScanService {

    enum Trigger { CRON, MANUAL, STARTUP }

    enum Status { QUEUED, RUNNING, SUCCESS, PARTIAL, FAILED }

    enum StepName { MAIL, PROCESS, INVESTMENTS, BALANCE, REPORT, PUSH }

    /** {@code WARNING} makes the run PARTIAL; {@code FAILED} also sends the "had problems" push. */
    enum StepResult { OK, SKIPPED_SMS_ONLY, SKIPPED_NOT_CONFIGURED, WARNING, FAILED }

    record Step(StepName name, StepResult result, String detail) {
    }

    record Balances(int ok, int gap, int stale) {
    }

    /** A number of instalments and what they add up to. */
    record Instalments(int count, long paise) {
    }

    /** {@code missed}: became missed in this run; {@code missedOpen}: all that are missed now. */
    record Investments(Instalments confirmed, Instalments upcoming, Instalments missed, int missedOpen) {
    }

    /** R-036-4. {@code balances} / {@code investments} null when that step failed. */
    record Report(SourceMode mode, MailStatus mailStatus, Instant mailLastFetchAt, LocalDate day, int smsIn,
                  int emailsIn, int txnsCreated, int txnsMerged, int reviewOpened, int errors, long spentPaise,
                  long openReviewCount, Balances balances, Investments investments) {
    }

    record ScanRunView(UUID id, Trigger trigger, Status status, SourceMode sourceMode, String mailStatus,
                       Instant startedAt, Instant finishedAt, Instant windowFrom, Instant windowTo, int smsIn,
                       int emailsIn, int txnsCreated, int txnsMerged, int reviewOpened, int errors,
                       List<Step> steps, Report report) {
    }

    record ScanRunPage(List<ScanRunView> items, String nextCursor) {
    }

    Optional<ScanRunView> latest();

    /** Newest first. */
    ScanRunPage list(int limit, String cursor);

    /** Starts a manual scan in the background. 409 {@code SCAN_RUNNING} if one is already going. @return its id */
    UUID start();

    /** Runs a scan now; empty if one is already going. */
    Optional<ScanRunView> run(Trigger trigger);
}
