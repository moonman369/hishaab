package in.moonman.hishaab.match.internal;

import in.moonman.hishaab.ingest.ProcessingRunCompleted;
import in.moonman.hishaab.match.BalanceCheck;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * R-035-4 until SPEC-036's scan exists: the balance check runs after every processing run, reprocess and
 * rebuild. A failure is logged and never undoes the processing ({@code hishaab.balance.check-after-processing},
 * off in tests, which call the check directly).
 */
@Component
class BalanceCheckTrigger {

    private static final Logger log = LoggerFactory.getLogger(BalanceCheckTrigger.class);

    private final BalanceCheck check;
    private final boolean enabled;

    BalanceCheckTrigger(BalanceCheck check,
                        @Value("${hishaab.balance.check-after-processing:true}") boolean enabled) {
        this.check = check;
        this.enabled = enabled;
    }

    @EventListener
    void on(ProcessingRunCompleted event) {
        if (!enabled) {
            return;
        }
        try {
            check.run();
        } catch (RuntimeException e) {
            log.error("event=balance_check_failed exception={}", e.getClass().getName(), e);
        }
    }
}
