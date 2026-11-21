package in.moonman.hishaab.match.internal;

import in.moonman.hishaab.review.ReviewResolver;
import in.moonman.hishaab.review.ReviewService.ReviewItemView;
import in.moonman.hishaab.review.ReviewService.ReviewType;
import java.util.Map;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * SPEC-035 answers: {@code {action:"ACK"}} for {@code BALANCE_GAP} and {@code BALANCE_STALE} — you have seen it.
 * Nothing changes; the items are about accounts, not messages, so no override is stored (they are not deleted
 * by rebuilds). {@code ADD_MANUAL} for a gap comes with manual transactions (SPEC-042).
 */
@Configuration
class BalanceResolvers {

    @Bean
    ReviewResolver balanceGapResolver() {
        return new Ack(ReviewType.BALANCE_GAP);
    }

    @Bean
    ReviewResolver balanceStaleResolver() {
        return new Ack(ReviewType.BALANCE_STALE);
    }

    record Ack(ReviewType type) implements ReviewResolver {

        @Override
        public void validate(ReviewItemView item, Map<String, Object> resolution) {
            Answers.action(resolution, "ACK");
        }

        @Override
        public void apply(ReviewItemView item, Map<String, Object> resolution) {
            // acknowledged; a gap that still exists stays answered, a stale account re-asks after staleDays
        }

        @Override
        public boolean storesOverride() {
            return false;
        }
    }
}
