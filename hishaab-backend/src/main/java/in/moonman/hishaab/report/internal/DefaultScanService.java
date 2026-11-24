package in.moonman.hishaab.report.internal;

import in.moonman.hishaab.report.ScanService;
import in.moonman.hishaab.shared.ApiException;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
class DefaultScanService implements ScanService {

    private static final Logger log = LoggerFactory.getLogger(DefaultScanService.class);

    private final ScanStore store;
    private final ScanRunner runner;
    private final TaskExecutor executor;

    DefaultScanService(ScanStore store, ScanRunner runner, @Qualifier("applicationTaskExecutor") TaskExecutor executor) {
        this.store = store;
        this.runner = runner;
        this.executor = executor;
    }

    @Override
    public Optional<ScanRunView> latest() {
        return store.latest();
    }

    @Override
    public ScanRunPage list(int limit, String cursor) {
        if (limit < 1 || limit > 100) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "limit must be 1-100");
        }
        return store.list(limit, cursor);
    }

    @Override
    public UUID start() {
        if (runner.isRunning() || store.hasRecentQueued()) {
            throw new ApiException(HttpStatus.CONFLICT, "SCAN_RUNNING", "a scan is already running");
        }
        UUID id = store.insert(Trigger.MANUAL, Status.QUEUED);
        executor.execute(() -> {
            try {
                runner.run(Trigger.MANUAL, id);
            } catch (RuntimeException e) {
                log.error("event=scan_failed id={} exception={}", id, e.getClass().getName());
            }
        });
        return id;
    }

    @Override
    public Optional<ScanRunView> run(Trigger trigger) {
        return runner.run(trigger, null);
    }
}
