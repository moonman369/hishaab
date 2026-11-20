package in.moonman.hishaab.ingest;

import java.time.Instant;

/**
 * Published synchronously (in its own transaction, still under the processing lock) after a reprocess has run.
 * Field overrides are re-applied on it, and after a full rebuild, overrides that found nothing to apply to become
 * {@code ORPHAN_OVERRIDE} questions (SPEC-034).
 *
 * @param rawMessageId the reprocessed message, or {@code null} for a full rebuild
 * @param startedAt    when this reprocess started (overrides replayed before this are stale)
 */
public record ReprocessingCompleted(String rawMessageId, Instant startedAt) {

    public boolean all() {
        return rawMessageId == null;
    }
}
