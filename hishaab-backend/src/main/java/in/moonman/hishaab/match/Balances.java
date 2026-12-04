package in.moonman.hishaab.match;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Current balances of savings accounts (Ayan, 2026-12-04). For each account: start from the newest known balance,
 * either one you set ({@code USER}) or one printed in an SMS ({@code SMS}), then add the credits and subtract the
 * debits after it. The transactions counted are the ones the balance check uses (SPEC-035 R-035-1: confirmed and
 * pending, plus hidden reversals, because that money did move). Credit cards are not listed: they print a limit.
 */
public interface Balances {

    enum AnchorSource { USER, SMS }

    /**
     * @param amountPaise null when no balance is known for this account yet (set one, or wait for an SMS that prints it)
     * @param asOf        time of the newest transaction counted, or of the anchor when nothing came after it
     * @param anchorPaise the starting balance used, and {@code anchorAt} its time
     */
    record AccountBalance(UUID accountId, String nickname, Long amountPaise, Instant asOf, AnchorSource anchorSource,
                          Long anchorPaise, Instant anchorAt) {
    }

    /** @param totalPaise sum of the known balances; {@code accountsWithoutBalance} are not in it */
    record Summary(long totalPaise, int accountsWithoutBalance, List<AccountBalance> accounts) {
    }

    Summary current();

    /**
     * Sets (replaces) the balance you know for a savings account.
     *
     * @throws in.moonman.hishaab.shared.ApiException ACCOUNT_NOT_FOUND, BALANCE_NOT_SUPPORTED (credit card),
     *                                                INVALID_BALANCE ({@code asOf} in the future)
     */
    AccountBalance set(UUID accountId, long amountPaise, Instant asOf);

    /** Removes the balance you set; the account falls back to printed balances. */
    void clear(UUID accountId);
}
