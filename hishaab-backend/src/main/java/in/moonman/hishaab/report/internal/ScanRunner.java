package in.moonman.hishaab.report.internal;

import in.moonman.hishaab.ingest.ProcessingService;
import in.moonman.hishaab.invest.InvestmentService;
import in.moonman.hishaab.mail.MailScan;
import in.moonman.hishaab.mail.MailScan.MailStatus;
import in.moonman.hishaab.mail.MailScan.SourceMode;
import in.moonman.hishaab.match.BalanceCheck;
import in.moonman.hishaab.notify.PushService;
import in.moonman.hishaab.query.SummaryQuery;
import in.moonman.hishaab.query.TransactionQuery.Filter;
import in.moonman.hishaab.report.ScanService.Balances;
import in.moonman.hishaab.report.ScanService.Report;
import in.moonman.hishaab.report.ScanService.ScanRunView;
import in.moonman.hishaab.report.ScanService.Status;
import in.moonman.hishaab.report.ScanService.Step;
import in.moonman.hishaab.report.ScanService.StepName;
import in.moonman.hishaab.report.ScanService.StepResult;
import in.moonman.hishaab.report.ScanService.Trigger;
import in.moonman.hishaab.report.internal.ScanStore.Counts;
import in.moonman.hishaab.report.internal.ScanStore.Window;
import in.moonman.hishaab.shared.AdvisoryLocks;
import in.moonman.hishaab.shared.TimeConfig;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** R-036-2: every step is attempted and recorded; a failing one never stops those after it. */
@Component
class ScanRunner {

    private static final Logger log = LoggerFactory.getLogger(ScanRunner.class);

    private final AdvisoryLocks locks;
    private final ScanStore store;
    private final MailScan mail;
    private final ProcessingService processing;
    private final InvestmentService investments;
    private final BalanceCheck balance;
    private final SummaryQuery summaries;
    private final PushService push;
    private final Clock clock;
    private final Duration processingWait;

    ScanRunner(AdvisoryLocks locks, ScanStore store, MailScan mail, ProcessingService processing,
               InvestmentService investments, BalanceCheck balance, SummaryQuery summaries, PushService push, Clock clock,
               @Value("${hishaab.scan.processing-wait:5m}") Duration processingWait) {
        this.locks = locks;
        this.store = store;
        this.mail = mail;
        this.processing = processing;
        this.investments = investments;
        this.balance = balance;
        this.summaries = summaries;
        this.push = push;
        this.clock = clock;
        this.processingWait = processingWait;
    }

    private interface Work {
        Step run() throws Exception;
    }

    /** @param queuedId a row already inserted (manual run), or null */
    Optional<ScanRunView> run(Trigger trigger, UUID queuedId) {
        Optional<ScanRunView> done = locks.tryWithLock(AdvisoryLocks.SCAN, () -> scan(trigger, queuedId));
        if (done.isEmpty()) {
            log.info("event=scan_skipped reason=already_running trigger={}", trigger);
            if (queuedId != null) {
                store.fail(queuedId);
            }
        }
        return done;
    }

    boolean isRunning() {
        return locks.tryWithLock(AdvisoryLocks.SCAN, () -> true).isEmpty();
    }

    private ScanRunView scan(Trigger trigger, UUID queuedId) {
        store.failInterrupted();
        UUID id = queuedId != null ? queuedId : store.insert(trigger, Status.QUEUED);
        try {
            return steps(id);
        } catch (RuntimeException e) { // the database itself, not a step
            store.fail(id);
            throw e;
        }
    }

    private ScanRunView steps(UUID id) {
        MailScan.State mailState = mail.state();
        store.begin(id, mailState);
        LocalDate today = LocalDate.now(clock.withZone(TimeConfig.IST));
        List<Step> steps = new ArrayList<>();

        step(steps, StepName.MAIL, () -> mailStep(mailState));
        step(steps, StepName.PROCESS, this::processStep);
        boolean invested = step(steps, StepName.INVESTMENTS, () -> {
            investments.refresh(today);
            return new Step(StepName.INVESTMENTS, StepResult.OK, null);
        });
        BalanceCheck.Result[] checked = new BalanceCheck.Result[1];
        step(steps, StepName.BALANCE, () -> { // always, in both modes (R-035-4)
            checked[0] = balance.run();
            return new Step(StepName.BALANCE, StepResult.OK, "accounts=" + checked[0].accountsChecked());
        });

        Window window = store.window();
        Counts counts = store.counts(window);
        int errorsBeforeReport = counts.messageErrors() + failures(steps);
        Report[] report = new Report[1];
        step(steps, StepName.REPORT, () -> {
            MailScan.State now = mail.state(); // the fetch may have changed it
            SummaryQuery.Summary day = summaries.summary(forDay(today), null);
            report[0] = new Report(now.mode(), now.status(), now.lastFetchAt(), today, counts.smsIn(), counts.emailsIn(),
                    counts.txnsCreated(), counts.txnsMerged(), counts.reviewOpened(), errorsBeforeReport,
                    day.spentPaise(), day.openReviewCount(), checked[0] == null ? null : balances(checked[0]),
                    invested ? store.investments(window, LocalDate.ofInstant(window.from(), TimeConfig.IST), today) : null);
            return new Step(StepName.REPORT, StepResult.OK, null);
        });
        step(steps, StepName.PUSH, () -> {
            if (report[0] == null) {
                return new Step(StepName.PUSH, StepResult.FAILED, "no report to send");
            }
            return pushed(push.sendToAll(PushText.TITLE, PushText.body(report[0])));
        });

        int errors = counts.messageErrors() + failures(steps);
        if (errors > 0) { // R-036-6, best effort
            try {
                push.sendToAll(PushText.TITLE, PushText.PROBLEM);
            } catch (RuntimeException e) {
                log.warn("event=scan_problem_push_failed exception={}", e.getClass().getName());
            }
        }
        boolean clean = steps.stream().noneMatch(s -> s.result() == StepResult.FAILED || s.result() == StepResult.WARNING);
        Status status = clean && errors == 0 ? Status.SUCCESS : Status.PARTIAL;
        store.finish(id, status, window, counts, errors, steps, report[0]);
        log.info("event=scan_finished id={} status={} sms={} emails={} errors={}", id, status, counts.smsIn(),
                counts.emailsIn(), errors);
        return store.find(id).orElseThrow();
    }

    private Step mailStep(MailScan.State state) {
        if (state.mode() == SourceMode.SMS_ONLY) {
            return new Step(StepName.MAIL, StepResult.SKIPPED_SMS_ONLY, null);
        }
        if (state.status() != MailStatus.CONNECTED) {
            return new Step(StepName.MAIL, StepResult.WARNING, state.status().name());
        }
        mail.fetch();
        return new Step(StepName.MAIL, StepResult.OK, null);
    }

    /** Another run (an upload, a rebuild) may hold the processing lock: wait for it, then make sure nothing is left. */
    private Step processStep() throws InterruptedException {
        long deadline = System.nanoTime() + processingWait.toNanos();
        while (true) {
            ProcessingService.ProcessingResult result = processing.processPending();
            if (result.ran()) {
                return new Step(StepName.PROCESS, StepResult.OK, "processed=" + result.processed());
            }
            if (System.nanoTime() > deadline) {
                return new Step(StepName.PROCESS, StepResult.FAILED, "PROCESSING_BUSY");
            }
            Thread.sleep(250);
        }
    }

    private static Step pushed(PushService.Delivery d) {
        if (!d.configured()) {
            return new Step(StepName.PUSH, StepResult.SKIPPED_NOT_CONFIGURED, null);
        }
        return new Step(StepName.PUSH, d.failed() > 0 ? StepResult.FAILED : StepResult.OK,
                "sent=" + d.sent() + " failed=" + d.failed());
    }

    /** Only the exception's type is kept: messages could quote SMS text (H-6). */
    private static boolean step(List<Step> steps, StepName name, Work work) {
        Step result;
        try {
            result = work.run();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            result = new Step(name, StepResult.FAILED, "InterruptedException");
        } catch (Exception e) {
            log.warn("event=scan_step_failed step={} exception={}", name, e.getClass().getName());
            result = new Step(name, StepResult.FAILED, e.getClass().getSimpleName());
        }
        steps.add(result);
        return result.result() == StepResult.OK;
    }

    private static int failures(List<Step> steps) {
        return (int) steps.stream().filter(s -> s.result() == StepResult.FAILED).count();
    }

    private static Balances balances(BalanceCheck.Result r) {
        int[] n = new int[BalanceCheck.Status.values().length];
        r.accounts().forEach(a -> n[a.status().ordinal()]++);
        return new Balances(n[BalanceCheck.Status.OK.ordinal()], n[BalanceCheck.Status.GAP.ordinal()],
                n[BalanceCheck.Status.STALE.ordinal()]);
    }

    private static Filter forDay(LocalDate day) {
        return new Filter(day, day, null, Set.of(), Set.of(), Set.of(), Set.of(), null, null, Set.of(), null, Set.of(),
                Set.of(), null);
    }
}
