package in.moonman.hishaab.report.internal;

import static org.assertj.core.api.Assertions.assertThat;

import in.moonman.hishaab.mail.MailScan.MailStatus;
import in.moonman.hishaab.mail.MailScan.SourceMode;
import in.moonman.hishaab.report.ScanService.Instalments;
import in.moonman.hishaab.report.ScanService.Investments;
import in.moonman.hishaab.report.ScanService.Report;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.support.CronExpression;

/** SPEC-036 R-036-1 / R-036-5, pure. */
class ScanRulesTest {

    private static Report report(SourceMode mode, MailStatus mail, int confirmed, int missed) {
        return new Report(mode, mail, null, LocalDate.of(2026, 11, 24), 11, 1, 5, 0, 1, 0, 342_000, 2, null,
                new Investments(new Instalments(confirmed, 0), new Instalments(0, 0), new Instalments(missed, 0), missed));
    }

    @Test
    void AC_036_04_pushText() {
        assertThat(PushText.body(report(SourceMode.SMS_ONLY, MailStatus.DISCONNECTED, 1, 0)))
                .isEqualTo("12 new · ₹3,420 spent · 1 SIP confirmed · 2 need review · SMS only");
        assertThat(PushText.body(report(SourceMode.SMS_AND_EMAIL, MailStatus.CONNECTED, 0, 1)))
                .isEqualTo("12 new · ₹3,420 spent · 1 SIP missed · 2 need review · SMS + email");
        assertThat(PushText.body(report(SourceMode.SMS_AND_EMAIL, MailStatus.REAUTH_REQUIRED, 0, 0)))
                .endsWith("· email needs reconnect");
    }

    @Test
    void rupeesUseIndianGrouping() {
        assertThat(PushText.rupees(0)).isEqualTo("₹0");
        assertThat(PushText.rupees(99_950)).isEqualTo("₹1,000");
        assertThat(PushText.rupees(12_345_678)).isEqualTo("₹1,23,457");
        assertThat(PushText.rupees(1_234_567_800)).isEqualTo("₹1,23,45,678");
        assertThat(PushText.rupees(-30_000)).isEqualTo("-₹300");
    }

    @Test
    void R_036_1_theServerRunsTheDelayAfterYourScanTime() {
        CronExpression tenPm = CronExpression.parse("0 0 22 * * *");
        ZoneId ist = ZoneId.of("Asia/Kolkata");
        Duration delay = Duration.ofMinutes(15);

        assertThat(ScanScheduler.nextRun(tenPm, ist, delay, Instant.parse("2026-11-24T10:00:00Z")))
                .isEqualTo("2026-11-24T16:45:00Z"); // 22:15 IST
        // between 22:00 and 22:15 the run is still to come today
        assertThat(ScanScheduler.nextRun(tenPm, ist, delay, Instant.parse("2026-11-24T16:35:00Z")))
                .isEqualTo("2026-11-24T16:45:00Z");
        assertThat(ScanScheduler.nextRun(tenPm, ist, delay, Instant.parse("2026-11-24T16:45:00Z")))
                .isEqualTo("2026-11-25T16:45:00Z");
        // a delay past midnight shifts the day
        assertThat(ScanScheduler.nextRun(CronExpression.parse("0 50 23 * * *"), ist, delay,
                Instant.parse("2026-11-24T18:25:00Z"))).isEqualTo("2026-11-24T18:35:00Z");
    }
}
