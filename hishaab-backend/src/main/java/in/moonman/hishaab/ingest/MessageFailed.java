package in.moonman.hishaab.ingest;

/**
 * Published inside the processing transaction when a message is classified {@code FAILED_TXN} (a debit that did
 * not go through). SPEC-046 uses it to mark instalments {@code FAILED}. Never becomes a transaction.
 */
public record MessageFailed(String rawMessageId) {
}
