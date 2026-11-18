package in.moonman.hishaab.match;

import java.util.UUID;

/** Published when a transaction gains evidence or a filled-in field (R-031-4, R-031-6). */
public record TransactionUpdated(UUID transactionId) {
}
