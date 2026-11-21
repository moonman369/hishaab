package in.moonman.hishaab.support;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/**
 * "Today" fixed at 2026-11-18 10:00 IST for date-rule tests. Import this exact class everywhere it is needed so
 * those test classes share one cached Spring context.
 */
@TestConfiguration
public class FixedClock {

    @Bean
    @Primary
    Clock fixedClock() {
        return Clock.fixed(Instant.parse("2026-11-18T04:30:00Z"), ZoneOffset.UTC); // 10:00 IST
    }
}
