package in.moonman.hishaab.match.web;

import in.moonman.hishaab.match.Balances;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Current balances of savings accounts, and the balance you set for one (Ayan, 2026-12-04). User auth. */
@RestController
class BalanceController {

    private final Balances balances;

    BalanceController(Balances balances) {
        this.balances = balances;
    }

    @Operation(operationId = "getBalances")
    @GetMapping("/api/v1/balances")
    Balances.Summary current() {
        return balances.current();
    }

    /** {@code asOf} defaults to now; it cannot be in the future. */
    @Operation(operationId = "setAccountBalance")
    @PutMapping("/api/v1/accounts/{id}/balance")
    Balances.AccountBalance set(@PathVariable UUID id, @Valid @RequestBody SetBalanceRequest request) {
        return balances.set(id, request.amountPaise(), request.asOf());
    }

    @Operation(operationId = "clearAccountBalance")
    @DeleteMapping("/api/v1/accounts/{id}/balance")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void clear(@PathVariable UUID id) {
        balances.clear(id);
    }

    record SetBalanceRequest(@NotNull Long amountPaise, Instant asOf) {
    }
}
