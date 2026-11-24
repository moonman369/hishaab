package in.moonman.hishaab.report.internal;

import in.moonman.hishaab.report.ScanService;
import in.moonman.hishaab.settings.SettingsChanged;
import in.moonman.hishaab.settings.SettingsService;
import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.concurrent.ScheduledFuture;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.TriggerContext;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/** R-036-1: your scan time plus the server delay, in your zone; a settings change re-registers it at once. */
@Component
@ConditionalOnProperty(name = "hishaab.scan.schedule", havingValue = "true", matchIfMissing = true)
class ScanScheduler {

    private static final Logger log = LoggerFactory.getLogger(ScanScheduler.class);

    private final SettingsService settings;
    private final ScanService scans;
    private final ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
    private ScheduledFuture<?> current;
    private Instant next;

    ScanScheduler(SettingsService settings, ScanService scans) {
        this.settings = settings;
        this.scans = scans;
        scheduler.setThreadNamePrefix("scan-");
        scheduler.initialize();
    }

    @EventListener(ApplicationReadyEvent.class)
    synchronized void register() {
        if (current != null) {
            current.cancel(false); // a scan already running finishes
        }
        CronExpression cron = CronExpression.parse(settings.scanCron());
        ZoneId zone = settings.scanZone();
        Duration delay = Duration.ofMinutes(settings.scanServerDelayMinutes());
        next = nextRun(cron, zone, delay, Instant.now());
        current = scheduler.schedule(this::tick, (TriggerContext c) -> {
            Instant last = c.lastScheduledExecution();
            Instant now = Instant.now();
            return nextRun(cron, zone, delay, last != null && last.isAfter(now) ? last : now);
        });
        log.info("event=scan_scheduled next={}", next);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void on(SettingsChanged event) {
        if (event.key().startsWith("scan.")) {
            register();
        }
    }

    /** The first time after {@code after} that is a cron time plus the delay; null if there is none. */
    static Instant nextRun(CronExpression cron, ZoneId zone, Duration delay, Instant after) {
        ZonedDateTime base = cron.next(after.minus(delay).atZone(zone));
        return base == null ? null : base.toInstant().plus(delay);
    }

    synchronized Instant next() {
        return next;
    }

    private void tick() {
        try {
            scans.run(ScanService.Trigger.CRON);
        } catch (RuntimeException e) {
            log.error("event=scan_failed trigger=CRON exception={}", e.getClass().getName());
        }
    }

    @PreDestroy
    void stop() {
        scheduler.shutdown();
    }
}
