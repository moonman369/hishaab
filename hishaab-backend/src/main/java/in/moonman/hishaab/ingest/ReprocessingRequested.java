package in.moonman.hishaab.ingest;

/**
 * Published synchronously inside the reprocess transaction, <b>before</b> parsed records are deleted, so modules
 * holding data derived from them (transactions and evidence, SPEC-031) can remove it first (R-015-7).
 *
 * @param rawMessageId the message being reprocessed, or {@code null} for "everything" (reprocess-all / rebuild)
 */
public record ReprocessingRequested(String rawMessageId) {

    public boolean all() {
        return rawMessageId == null;
    }
}
