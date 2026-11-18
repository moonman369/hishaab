package in.moonman.hishaab.match;

import java.util.UUID;

/** Published inside the processing transaction when a transaction is created (R-031-6). SPEC-032 listens. */
public record TransactionCreated(UUID transactionId) {
}
