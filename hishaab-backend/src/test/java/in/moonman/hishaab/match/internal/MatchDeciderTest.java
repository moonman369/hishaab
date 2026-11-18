package in.moonman.hishaab.match.internal;

import static org.assertj.core.api.Assertions.assertThat;

import in.moonman.hishaab.match.internal.MatchDecider.AmbiguousRecord;
import in.moonman.hishaab.match.internal.MatchDecider.Attach;
import in.moonman.hishaab.match.internal.MatchDecider.Cand;
import in.moonman.hishaab.match.internal.MatchDecider.Create;
import in.moonman.hishaab.match.internal.MatchDecider.Decision;
import in.moonman.hishaab.match.internal.MatchDecider.EmailOnly;
import in.moonman.hishaab.match.internal.MatchDecider.Method;
import in.moonman.hishaab.match.internal.MatchDecider.Rec;
import in.moonman.hishaab.shared.Channel;
import in.moonman.hishaab.shared.Direction;
import in.moonman.hishaab.shared.Source;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** SPEC-031 decision rules, without a database. */
class MatchDeciderTest {

    private static final Duration WINDOW = Duration.ofMinutes(180);
    private static final Instant T = Instant.parse("2026-11-15T04:30:00Z");
    private static final UUID ACCOUNT = UUID.randomUUID();

    private static Rec rec(Source source, String ref, Instant at, Channel channel) {
        return new Rec(source, 45_000, Direction.DR, ACCOUNT, channel, ref, at);
    }

    private static Cand cand(Set<Source> sources, String ref, Instant at, Channel channel) {
        return new Cand(UUID.randomUUID(), 45_000, Direction.DR, ACCOUNT, channel, ref, at, sources);
    }

    private static Decision decide(Rec r, Optional<Cand> refHit, List<Cand> pool) {
        return MatchDecider.decide(r, refHit, pool, WINDOW);
    }

    @Test
    void R_031_1_refHitWithSameAmountAttaches() {
        Cand hit = cand(Set.of(Source.SMS), "123456789012", T, Channel.UPI);

        assertThat(decide(rec(Source.EMAIL, "123456789012", T, Channel.UPI), Optional.of(hit), List.of()))
                .isEqualTo(new Attach(hit.id(), Method.REF));
    }

    @Test
    void R_031_1_refHitEvenFromTheSameSourceAttaches() {
        Cand hit = cand(Set.of(Source.SMS), "123456789012", T, Channel.UPI);

        assertThat(decide(rec(Source.SMS, "123456789012", T, Channel.UPI), Optional.of(hit), List.of()))
                .isInstanceOf(Attach.class);
    }

    @Test
    void refHitWithDifferentAmountIsAQuestionNotAMatch() {
        Cand hit = new Cand(UUID.randomUUID(), 99_900, Direction.DR, ACCOUNT, Channel.UPI, "123456789012", T,
                Set.of(Source.SMS));

        assertThat(decide(rec(Source.SMS, "123456789012", T, Channel.UPI), Optional.of(hit), List.of()))
                .isEqualTo(new AmbiguousRecord(List.of(hit.id()), "REF_AMOUNT_MISMATCH"));
    }

    @Test
    void R_031_2_sameSourceIsNeverAWindowCandidate() {
        Cand sms = cand(Set.of(Source.SMS), null, T.minusSeconds(120), Channel.CARD);

        assertThat(decide(rec(Source.SMS, null, T, Channel.CARD), Optional.empty(), List.of(sms)))
                .isEqualTo(new Create(false, List.of()));
    }

    @Test
    void R_031_3_oneStrongCandidateFromTheOtherSourceAttaches() {
        Cand sms = cand(Set.of(Source.SMS), null, T, Channel.OTHER);

        assertThat(decide(rec(Source.EMAIL, null, T.plus(Duration.ofMinutes(40)), Channel.OTHER), Optional.empty(),
                List.of(sms))).isEqualTo(new Attach(sms.id(), Method.WINDOW));
    }

    @Test
    void R_031_3_outsideTheWindowIsNotACandidate() {
        Cand sms = cand(Set.of(Source.SMS), null, T, Channel.OTHER);

        assertThat(decide(rec(Source.EMAIL, null, T.plus(Duration.ofHours(5)), Channel.OTHER), Optional.empty(),
                List.of(sms))).isInstanceOf(EmailOnly.class);
    }

    @Test
    void R_031_3_channelMismatchIsNotStrong() {
        Cand sms = cand(Set.of(Source.SMS), null, T, Channel.CARD);

        Decision d = decide(rec(Source.EMAIL, null, T, Channel.UPI), Optional.empty(), List.of(sms));

        assertThat(d).isEqualTo(new AmbiguousRecord(List.of(sms.id()), "MULTIPLE_CANDIDATES"));
    }

    @Test
    void R_031_3_twoCandidatesForAnSmsMakeAPendingTransaction() {
        Cand a = cand(Set.of(Source.EMAIL), null, T, Channel.UPI);
        Cand b = cand(Set.of(Source.EMAIL), null, T.plusSeconds(60), Channel.UPI);

        assertThat(decide(rec(Source.SMS, null, T, Channel.UPI), Optional.empty(), List.of(a, b)))
                .isEqualTo(new Create(true, List.of(a.id(), b.id())));
    }

    @Test
    void R_031_9_emailWithNothingToAttachToNeverCreates() {
        assertThat(decide(rec(Source.EMAIL, "123456789012", T, Channel.UPI), Optional.empty(), List.of()))
                .isInstanceOf(EmailOnly.class);
    }

    @Test
    void differentRefsAreDifferentPayments() {
        Cand sms = cand(Set.of(Source.SMS), "111111111111", T, Channel.UPI);

        assertThat(decide(rec(Source.EMAIL, "222222222222", T, Channel.UPI), Optional.empty(), List.of(sms)))
                .isInstanceOf(EmailOnly.class);
    }

    @Test
    void unknownAccountMeansNoWindowMatch() {
        Cand sms = cand(Set.of(Source.SMS), null, T, Channel.OTHER);
        Rec noAccount = new Rec(Source.EMAIL, 45_000, Direction.DR, null, Channel.OTHER, null, T);

        assertThat(decide(noAccount, Optional.empty(), List.of(sms))).isInstanceOf(EmailOnly.class);
    }

    @Test
    void channelsCompatibility() {
        assertThat(MatchDecider.channelsCompatible(Channel.UPI, Channel.UPI)).isTrue();
        assertThat(MatchDecider.channelsCompatible(Channel.UPI, Channel.OTHER)).isTrue();
        assertThat(MatchDecider.channelsCompatible(Channel.UPI, Channel.CARD)).isFalse();
    }
}
