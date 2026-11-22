package in.moonman.hishaab.query.web;

import io.swagger.v3.oas.annotations.Operation;
import in.moonman.hishaab.query.SummaryQuery;
import in.moonman.hishaab.query.SummaryQuery.GroupBy;
import in.moonman.hishaab.query.SummaryQuery.Summary;
import java.util.List;
import java.util.Locale;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** SPEC-041 {@code GET /api/v1/summary}: SPEC-040's filters (except {@code status}) plus {@code groupBy}. */
@RestController
class SummaryController {

    private final SummaryQuery summaries;

    SummaryController(SummaryQuery summaries) {
        this.summaries = summaries;
    }

    @Operation(operationId = "getSummary")
    @GetMapping("/api/v1/summary")
    Summary summary(@RequestParam(required = false) String from, @RequestParam(required = false) String to,
                    @RequestParam(required = false) String direction,
                    @RequestParam(required = false) List<String> kind,
                    @RequestParam(required = false) List<String> accountId,
                    @RequestParam(required = false) List<String> categoryId,
                    @RequestParam(required = false) List<String> merchantId,
                    @RequestParam(required = false) Long minPaise, @RequestParam(required = false) Long maxPaise,
                    @RequestParam(required = false) List<String> channel,
                    @RequestParam(required = false) String source,
                    @RequestParam(required = false) List<String> categorySource,
                    @RequestParam(required = false) String q,
                    @RequestParam(required = false) String groupBy) {
        return summaries.summary(TransactionController.filter(from, to, direction, kind, accountId, categoryId,
                        merchantId, minPaise, maxPaise, channel, source, null, categorySource, q),
                groupBy == null ? null
                        : TransactionController.parse("groupBy", groupBy, v -> GroupBy.valueOf(v.toUpperCase(Locale.ROOT))));
    }
}
