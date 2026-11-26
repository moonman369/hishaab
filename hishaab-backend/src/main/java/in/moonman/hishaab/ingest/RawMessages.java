package in.moonman.hishaab.ingest;

import in.moonman.hishaab.shared.Source;
import java.time.Instant;
import java.util.Optional;

/** Read-only access to stored messages for modules that need their text (never logged, H-6). */
public interface RawMessages {

    Optional<RawView> find(String rawMessageId);

    /** {@code status}: NEW CLASSIFIED PARSED IGNORED FAILED ERROR; {@code ignoreReason}: why, for IGNORED / FAILED. */
    record RawView(String id, Source source, String sender, String body, Instant receivedAt, Instant ingestedAt,
                   String status, String ignoreReason) {
    }
}
