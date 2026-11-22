package in.moonman.hishaab.match.web;

import io.swagger.v3.oas.annotations.Operation;
import in.moonman.hishaab.ingest.ProcessingService;
import in.moonman.hishaab.ingest.ProcessingService.ProcessingResult;
import in.moonman.hishaab.review.ReviewService;
import in.moonman.hishaab.review.ReviewService.ReviewType;
import in.moonman.hishaab.shared.AuditLog;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * R-034-6: {@code POST /api/v1/admin/rebuild} (user auth only). Rebuilds all derived data from raw messages, then
 * replays your answers and edits. Runs synchronously under the processing lock.
 */
@RestController
class RebuildController {

    private final ProcessingService processing;
    private final ReviewService review;
    private final JdbcTemplate jdbc;
    private final AuditLog audit;

    RebuildController(ProcessingService processing, ReviewService review, JdbcTemplate jdbc, AuditLog audit) {
        this.processing = processing;
        this.review = review;
        this.jdbc = jdbc;
        this.audit = audit;
    }

    record RebuildSummary(long transactionsBefore, long transactionsAfter, long orphans, int messagesProcessed,
                          int errors) {
    }

    @Operation(operationId = "rebuildDerivedData")
    @PostMapping("/api/v1/admin/rebuild")
    RebuildSummary rebuild() {
        long before = transactions();
        long orphansBefore = review.openCount(ReviewType.ORPHAN_OVERRIDE);
        ProcessingResult result = processing.reprocessAll();
        RebuildSummary summary = new RebuildSummary(before, transactions(),
                Math.max(0, review.openCount(ReviewType.ORPHAN_OVERRIDE) - orphansBefore),
                result.processed(), result.errors());
        audit.user("rebuild", null, "REBUILD", Map.of("transactionsBefore", summary.transactionsBefore(),
                "transactionsAfter", summary.transactionsAfter(), "orphans", summary.orphans()));
        return summary;
    }

    private long transactions() {
        Long n = jdbc.queryForObject("SELECT count(*) FROM transaction", Long.class);
        return n == null ? 0 : n;
    }
}
