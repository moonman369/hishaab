package in.moonman.hishaab.report.internal;

import static org.assertj.core.api.Assertions.assertThat;

import in.moonman.hishaab.support.IntegrationTest;
import java.net.http.HttpRequest;
import java.time.Instant;
import java.time.ZoneId;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

@TestPropertySource(properties = "hishaab.scan.schedule=true")
class ScanSchedulerIT extends IntegrationTest {

    @Autowired
    ScanScheduler scheduler;

    @AfterEach
    void restore() {
        restoreDefaultSettings();
    }

    @Test
    void AC_036_01_changingTheScanTimeReschedulesWithoutARestart() {
        Instant before = scheduler.next();

        var response = send(request("/api/v1/settings").header("Authorization", basic(TEST_USER, TEST_PASSWORD))
                .header("Content-Type", "application/json").method("PATCH", HttpRequest.BodyPublishers.ofString(
                        "{\"scan.cron\":\"0 30 3 1 1 *\",\"scan.serverDelayMinutes\":20}")).build());

        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        var next = scheduler.next().atZone(ZoneId.of("Asia/Kolkata"));
        assertThat(scheduler.next()).isNotEqualTo(before);
        assertThat(next.getMonthValue()).isEqualTo(1);
        assertThat(next.toLocalTime()).hasToString("03:50"); // 03:30 + 20 minutes
    }
}
