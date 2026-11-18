package in.moonman.hishaab.match.internal;

import in.moonman.hishaab.shared.Channel;
import in.moonman.hishaab.shared.Direction;
import in.moonman.hishaab.shared.Source;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * SPEC-031 decision function (HLD §4.4). Pure: given a parsed record and the transactions it could belong to,
 * says what to do. Persistence lives in {@link Matcher}.
 */
final class MatchDecider {

    enum Method { FIRST, REF, WINDOW, MANUAL }

    /** The record being matched. {@code accountId} null = account unknown (no window match possible). */
    record Rec(Source source, long amountPaise, Direction direction, UUID accountId, Channel channel, String refNo,
               Instant txnTime) {
    }

    /** An existing transaction, with the sources of its evidence (for the same-source rule, R-031-2). */
    record Cand(UUID id, long amountPaise, Direction direction, UUID accountId, Channel channel, String refNo,
                Instant txnTime, Set<Source> sources) {
    }

    sealed interface Decision permits Attach, Create, EmailOnly, AmbiguousRecord {
    }

    /** Attach the record as evidence to an existing transaction. */
    record Attach(UUID transactionId, Method method) implements Decision {
    }

    /** SMS only: create a transaction; {@code pending} with the candidates listed for review (R-031-3). */
    record Create(boolean pending, List<UUID> candidateIds) implements Decision {
    }

    /** Email with nothing to attach to: no transaction, review EMAIL_ONLY (R-031-9). */
    record EmailOnly() implements Decision {
    }

    /** No transaction; a review lists the candidates (email ambiguity, or a ref whose amount disagrees). */
    record AmbiguousRecord(List<UUID> candidateIds, String reason) implements Decision {
    }

    private MatchDecider() {
    }

    static Decision decide(Rec r, Optional<Cand> refHit, List<Cand> pool, Duration window) {
        // R-031-1: same (ref, direction) is the same payment, never a second transaction ...
        if (refHit.isPresent()) {
            Cand hit = refHit.get();
            if (hit.amountPaise() == r.amountPaise()) {
                return new Attach(hit.id(), Method.REF);
            }
            // ... but a different amount under the same ref is not something to guess about (H-9).
            return new AmbiguousRecord(List.of(hit.id()), "REF_AMOUNT_MISMATCH");
        }

        // R-031-3 window candidates, with the same-source rule (R-031-2).
        List<Cand> candidates = pool.stream().filter(c -> isWindowCandidate(r, c, window)).toList();

        if (candidates.isEmpty()) {
            return r.source() == Source.SMS ? new Create(false, List.of()) : new EmailOnly();
        }
        if (candidates.size() == 1 && channelsCompatible(r.channel(), candidates.getFirst().channel())) {
            return new Attach(candidates.getFirst().id(), Method.WINDOW);
        }
        List<UUID> ids = candidates.stream().map(Cand::id).toList();
        return r.source() == Source.SMS ? new Create(true, ids) : new AmbiguousRecord(ids, "MULTIPLE_CANDIDATES");
    }

    static boolean isWindowCandidate(Rec r, Cand c, Duration window) {
        return r.accountId() != null
                && r.accountId().equals(c.accountId())
                && c.amountPaise() == r.amountPaise()
                && c.direction() == r.direction()
                && !c.sources().contains(r.source())                                 // L3: never same source
                && Duration.between(c.txnTime(), r.txnTime()).abs().compareTo(window) <= 0
                && (c.refNo() == null || r.refNo() == null || Objects.equals(c.refNo(), r.refNo()));
    }

    /** Equal, or one side unknown ({@code OTHER}). */
    static boolean channelsCompatible(Channel a, Channel b) {
        return a == b || a == Channel.OTHER || b == Channel.OTHER;
    }
}
