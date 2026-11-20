package in.moonman.hishaab.shared;

import java.time.Clock;
import java.time.ZoneId;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** One injectable clock, so date-dependent rules (e.g. "today" for instalments) can be tested with a fixed date. */
@Configuration
public class TimeConfig {

    /** Dates that mean something to you (due dates, "today") are IST (SPEC §2.4). */
    public static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }
}
