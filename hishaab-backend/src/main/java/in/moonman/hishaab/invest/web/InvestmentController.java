package in.moonman.hishaab.invest.web;

import io.swagger.v3.oas.annotations.Operation;
import in.moonman.hishaab.invest.InvestmentService;
import in.moonman.hishaab.invest.InvestmentService.Created;
import in.moonman.hishaab.invest.InvestmentService.InstalmentStatus;
import in.moonman.hishaab.invest.InvestmentService.InstalmentView;
import in.moonman.hishaab.invest.InvestmentService.InvestmentInput;
import in.moonman.hishaab.invest.InvestmentService.InvestmentPatch;
import in.moonman.hishaab.invest.InvestmentService.InvestmentView;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** SPEC-045 API (user auth). Validation lives in the service (R-045-1). */
@RestController
class InvestmentController {

    private final InvestmentService investments;

    InvestmentController(InvestmentService investments) {
        this.investments = investments;
    }

    @Operation(operationId = "createInvestment")
    @PostMapping("/api/v1/investments")
    @ResponseStatus(HttpStatus.CREATED)
    Created create(@RequestBody InvestmentInput input) {
        return investments.create(input);
    }

    @Operation(operationId = "previewInvestment")
    @PostMapping("/api/v1/investments/preview")
    Map<String, List<LocalDate>> preview(@RequestBody InvestmentInput input) {
        return Map.of("nextDueDates", investments.preview(input));
    }

    @Operation(operationId = "listInvestments")
    @GetMapping("/api/v1/investments")
    List<InvestmentView> list(@RequestParam(required = false) Boolean active) {
        return investments.list(active);
    }

    @Operation(operationId = "getInvestment")
    @GetMapping("/api/v1/investments/{id}")
    InvestmentView get(@PathVariable UUID id) {
        return investments.get(id);
    }

    @Operation(operationId = "updateInvestment")
    @PatchMapping("/api/v1/investments/{id}")
    InvestmentView update(@PathVariable UUID id, @RequestBody InvestmentPatch patch) {
        return investments.update(id, patch);
    }

    @Operation(operationId = "deactivateInvestment")
    @DeleteMapping("/api/v1/investments/{id}")
    InvestmentView deactivate(@PathVariable UUID id) {
        return investments.deactivate(id);
    }

    @Operation(operationId = "listInvestmentInstalments")
    @GetMapping("/api/v1/investments/{id}/instalments")
    List<InstalmentView> instalmentsOf(@PathVariable UUID id, @RequestParam(required = false) LocalDate from,
                                       @RequestParam(required = false) LocalDate to) {
        return investments.instalments(id, from, to);
    }

    @Operation(operationId = "listInstalments")
    @GetMapping("/api/v1/instalments")
    List<InstalmentView> instalments(@RequestParam(required = false) Set<InstalmentStatus> status,
                                     @RequestParam(required = false) LocalDate from,
                                     @RequestParam(required = false) LocalDate to) {
        return investments.instalments(status, from, to);
    }

    /** {@code {status?, note?}} sets your status; {@code {revert:true}} removes it (R-045-6). */
    @Operation(operationId = "updateInstalment")
    @PatchMapping("/api/v1/instalments/{id}")
    InstalmentView patchInstalment(@PathVariable UUID id, @RequestBody InstalmentPatch patch) {
        if (Boolean.TRUE.equals(patch.revert())) {
            return investments.revert(id);
        }
        return investments.setStatus(id, patch.status(), patch.note());
    }

    record InstalmentPatch(InstalmentStatus status, String note, Boolean revert) {
    }
}
