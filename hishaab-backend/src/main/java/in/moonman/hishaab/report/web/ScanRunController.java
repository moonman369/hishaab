package in.moonman.hishaab.report.web;

import in.moonman.hishaab.report.ScanService;
import in.moonman.hishaab.report.ScanService.ScanRunPage;
import in.moonman.hishaab.report.ScanService.ScanRunView;
import in.moonman.hishaab.shared.ApiException;
import io.swagger.v3.oas.annotations.Operation;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** SPEC-036 {@code /api/v1/scan-runs}. */
@RestController
@RequestMapping("/api/v1/scan-runs")
class ScanRunController {

    record Started(UUID id) {
    }

    private final ScanService scans;

    ScanRunController(ScanService scans) {
        this.scans = scans;
    }

    @Operation(operationId = "getLatestScanRun")
    @GetMapping("/latest")
    ScanRunView latest() {
        return scans.latest().orElseThrow(() ->
                new ApiException(HttpStatus.NOT_FOUND, "SCAN_RUN_NOT_FOUND", "no scan has run yet"));
    }

    @Operation(operationId = "listScanRuns")
    @GetMapping
    ScanRunPage list(@RequestParam(defaultValue = "20") int limit, @RequestParam(required = false) String cursor) {
        return scans.list(limit, cursor);
    }

    @Operation(operationId = "startScan")
    @PostMapping
    @ResponseStatus(HttpStatus.ACCEPTED)
    Started start() {
        return new Started(scans.start());
    }
}
