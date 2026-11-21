package in.moonman.hishaab.match;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * SPEC-035: the balance check over savings accounts. Mandatory on every scan (R-035-4); SPEC-036 calls
 * {@link #run()} and records the result as a scan step.
 */
public interface BalanceCheck {

    enum Status { OK, GAP, STALE }

    /** @param lastBalanceAt time of the newest transaction carrying a printed balance, or null if none */
    record AccountStatus(UUID accountId, Status status, Instant lastBalanceAt) {
    }

    /** @param gapsFound gaps in the data right now; {@code openedGaps}/{@code openedStale} new questions this run */
    record Result(int accountsChecked, int gapsFound, int openedGaps, int closedGaps, int staleAccounts,
                  int openedStale, List<AccountStatus> accounts) {
    }

    /** Checks every savings account, opens / auto-closes {@code BALANCE_GAP} and {@code BALANCE_STALE} items. */
    Result run();

    /** R-035-8: per savings account (credit cards print a limit, not a balance: not listed). */
    List<AccountStatus> statuses();
}
