package in.moonman.hishaab.report;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;

import in.moonman.hishaab.ingest.ProcessingService;
import in.moonman.hishaab.ingest.SmsId;
import in.moonman.hishaab.mail.MailScan;
import in.moonman.hishaab.mail.MailScan.MailStatus;
import in.moonman.hishaab.mail.MailScan.SourceMode;
import in.moonman.hishaab.notify.PushSender;
import in.moonman.hishaab.report.ScanService.ScanRunView;
import in.moonman.hishaab.report.ScanService.Status;
import in.moonman.hishaab.report.ScanService.StepName;
import in.moonman.hishaab.report.ScanService.StepResult;
import in.moonman.hishaab.report.ScanService.Trigger;
import in.moonman.hishaab.shared.AdvisoryLocks;
import in.moonman.hishaab.support.IntegrationTest;
import java.net.http.HttpResponse;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import tools.jackson.databind.JsonNode;

/**
 * SPEC-036 end to end with fake mail and push. Each test first runs a scan to close the previous window, so the
 * next one counts only its own messages.
 */
@Import(ScanIT.Fakes.class)
class ScanIT extends IntegrationTest {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    @Autowired
    ScanService scans;

    @Autowired
    FakeMail mail;

    @Autowired
    FakePush push;

    @Autowired
    AdvisoryLocks locks;

    @MockitoSpyBean
    ProcessingService processing;

    private String tag;
    private String fcm;

    @BeforeEach
    void setUp() {
        tag = UUID.randomUUID().toString().substring(0, 6).toUpperCase(Locale.ROOT);
        fcm = "fcm-" + UUID.randomUUID();
        jdbc.update("INSERT INTO device (id, name, token_hash, fcm_token) VALUES (?, 'scan phone', ?, ?)",
                UUID.randomUUID(), UUID.randomUUID().toString(), fcm);
        jdbc.update("UPDATE investment SET active = false WHERE active");
        mail.reset();
        scans.run(Trigger.CRON);
        push.reset();
    }

    @AfterEach
    void tearDown() {
        mail.reset();
        push.reset();
        jdbc.update("UPDATE device SET fcm_token = NULL WHERE fcm_token = ?", fcm);
        jdbc.update("UPDATE investment SET active = false WHERE active");
    }

    @Test
    void AC_036_06_and_03_and_04_fullScanWithEmailOff() {
        sms(321);
        sms(123);

        ScanRunView run = scans.run(Trigger.CRON).orElseThrow();

        assertThat(run.status()).as(run.steps().toString()).isEqualTo(Status.SUCCESS);
        assertThat(run.sourceMode()).isEqualTo(SourceMode.SMS_ONLY);
        assertThat(run.mailStatus()).isNull();
        assertThat(run.smsIn()).isEqualTo(2);
        assertThat(run.emailsIn()).isZero();
        assertThat(run.txnsCreated()).isEqualTo(2);
        assertThat(result(run, StepName.MAIL)).isEqualTo(StepResult.SKIPPED_SMS_ONLY);
        assertThat(result(run, StepName.BALANCE)).isEqualTo(StepResult.OK); // AC-035-7
        assertThat(mail.fetches).isZero();
        JsonNode day = json(getAuthenticated("/api/v1/summary?from=" + today() + "&to=" + today()));
        assertThat(run.report().spentPaise()).isEqualTo(day.path("spentPaise").asLong());
        assertThat(run.report().openReviewCount()).isEqualTo(day.path("openReviewCount").asLong());
        assertThat(day.path("sourceMode").asString()).isEqualTo("SMS_ONLY");
        assertThat(day.path("lastScanAt").asString()).isEqualTo(run.finishedAt().toString());
        assertThat(push.to(fcm)).singleElement().satisfies(m -> {
            assertThat(m.title()).isEqualTo("Hishaab daily scan");
            assertThat(m.body()).startsWith("2 new · ₹").endsWith("need review · SMS only").doesNotContain(tag);
        });
    }

    @Test
    void aRebuildDoesNotReportOldTransactionsAsNew() {
        sms(222);
        scans.run(Trigger.CRON);

        processing.reprocessAll();
        ScanRunView run = scans.run(Trigger.CRON).orElseThrow();

        assertThat(run.smsIn()).isZero();
        assertThat(run.txnsCreated()).isZero();
    }

    @Test
    void AC_036_02_aFailingMailFetchNeverStopsTheRest() {
        mail.state = new MailScan.State(SourceMode.SMS_AND_EMAIL, MailStatus.CONNECTED, null);
        mail.failing = true;
        String raw = sms(111);

        ScanRunView run = scans.run(Trigger.CRON).orElseThrow();

        assertThat(run.status()).isEqualTo(Status.PARTIAL);
        assertThat(run.errors()).isEqualTo(1);
        assertThat(result(run, StepName.MAIL)).isEqualTo(StepResult.FAILED);
        assertThat(result(run, StepName.BALANCE)).isEqualTo(StepResult.OK);
        assertThat(jdbc.queryForObject("SELECT status FROM raw_message WHERE id = ?", String.class, raw)).isEqualTo("PARSED");
        assertThat(push.to(fcm)).extracting(Sent::body).hasSize(2)
                .last().isEqualTo("Scan had problems — open Sync status"); // R-036-6
    }

    @Test
    void AC_036_07_reauthRequiredSkipsMailWithAWarning() {
        mail.state = new MailScan.State(SourceMode.SMS_AND_EMAIL, MailStatus.REAUTH_REQUIRED, null);

        ScanRunView run = scans.run(Trigger.CRON).orElseThrow();

        assertThat(run.status()).isEqualTo(Status.PARTIAL);
        assertThat(result(run, StepName.MAIL)).isEqualTo(StepResult.WARNING);
        assertThat(mail.fetches).isZero();
        assertThat(push.to(fcm)).singleElement().extracting(Sent::body).asString().endsWith("email needs reconnect");
    }

    @Test
    void AC_035_07_theBalanceCheckRunsWhateverElseFails() {
        doThrow(new IllegalStateException("boom")).when(processing).processPending();

        ScanRunView run = scans.run(Trigger.CRON).orElseThrow();

        assertThat(run.status()).isEqualTo(Status.PARTIAL);
        assertThat(result(run, StepName.PROCESS)).isEqualTo(StepResult.FAILED);
        assertThat(result(run, StepName.BALANCE)).isEqualTo(StepResult.OK);
        assertThat(run.report().balances()).isNotNull();
    }

    @Test
    void aBusyProcessorIsWaitedForThenRecorded() {
        doReturn(ProcessingService.ProcessingResult.notRun()).when(processing).processPending();

        ScanRunView run = scans.run(Trigger.CRON).orElseThrow();

        assertThat(run.steps()).filteredOn(s -> s.name() == StepName.PROCESS).singleElement()
                .satisfies(s -> assertThat(s.detail()).isEqualTo("PROCESSING_BUSY"));
        assertThat(run.status()).isEqualTo(Status.PARTIAL);
    }

    @Test
    void AC_036_05_investmentLines() {
        // other classes' leftovers may fall due in this very window on some dates
        jdbc.update("UPDATE instalment SET status = 'SKIPPED', status_source = 'USER' WHERE status IN ('MISSED', 'SCHEDULED')");
        int missedBefore = jdbc.queryForObject("SELECT count(*) FROM instalment WHERE status = 'MISSED'", Integer.class);
        long amount = 700 + ThreadLocalRandom.current().nextInt(200);
        UUID confirmed = investment(amount * 100, today());
        instalment(confirmed, today(), amount * 100);
        sms(amount, "ICCL MUTUAL FUND " + tag);
        instalment(investment(200_000, today().plusDays(3)), today().plusDays(3), 200_000);
        // due + 3 days grace + 1 = today; the previous window is moved to yesterday so this run crosses that day
        instalment(investment(300_000, today().minusDays(4)), today().minusDays(4), 300_000);
        jdbc.update("UPDATE scan_run SET window_to = window_to - interval '1 day'");

        ScanRunView run = scans.run(Trigger.CRON).orElseThrow();

        var lines = run.report().investments();
        assertThat(lines.confirmed()).isEqualTo(new ScanService.Instalments(1, amount * 100));
        assertThat(lines.upcoming().count()).isEqualTo(1);
        assertThat(lines.upcoming().paise()).isEqualTo(200_000);
        assertThat(lines.missed()).isEqualTo(new ScanService.Instalments(1, 300_000));
        assertThat(lines.missedOpen()).isEqualTo(missedBefore + 1);
        assertThat(push.to(fcm)).singleElement().extracting(Sent::body).asString()
                .contains("1 SIP confirmed · 1 SIP missed");
    }

    @Test
    void aTokenTheServiceNoLongerKnowsIsForgotten() {
        push.gone = fcm;

        ScanRunView run = scans.run(Trigger.CRON).orElseThrow();

        assertThat(result(run, StepName.PUSH)).isEqualTo(StepResult.OK);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM device WHERE fcm_token = ?", Integer.class, fcm)).isZero();
    }

    @Test
    void R_036_3_onlyOneScanAtATimeAndAManualRunReturnsItsId() throws Exception {
        locks.tryWithLock(AdvisoryLocks.SCAN, () -> {
            assertThat(scans.run(Trigger.CRON)).isEmpty();
            HttpResponse<String> busy = postJsonAuthenticated("/api/v1/scan-runs", "");
            assertThat(busy.statusCode()).isEqualTo(409);
            assertThat(json(busy).path("code").asString()).isEqualTo("SCAN_RUNNING");
            return true;
        });

        HttpResponse<String> started = postJsonAuthenticated("/api/v1/scan-runs", "");

        assertThat(started.statusCode()).as(started.body()).isEqualTo(202);
        String id = json(started).path("id").asString();
        JsonNode latest = null;
        for (int i = 0; i < 100; i++) {
            latest = json(getAuthenticated("/api/v1/scan-runs/latest"));
            if (latest.path("status").asString().equals("SUCCESS")) {
                break;
            }
            Thread.sleep(100);
        }
        assertThat(latest.path("id").asString()).isEqualTo(id);
        assertThat(latest.path("trigger").asString()).isEqualTo("MANUAL");
        assertThat(latest.path("status").asString()).isEqualTo("SUCCESS");
        JsonNode first = json(getAuthenticated("/api/v1/scan-runs?limit=1"));
        JsonNode second = json(getAuthenticated("/api/v1/scan-runs?limit=1&cursor=" + first.path("nextCursor").asString()));
        assertThat(second.path("items").get(0).path("id").asString()).isNotEqualTo(id);
    }

    @Test
    void aRunThatDiedIsMarkedFailedByTheNextOne() {
        UUID dead = UUID.randomUUID();
        jdbc.update("INSERT INTO scan_run (id, trigger, status) VALUES (?, 'CRON', 'RUNNING')", dead);

        scans.run(Trigger.CRON);

        assertThat(jdbc.queryForObject("SELECT status FROM scan_run WHERE id = ?", String.class, dead)).isEqualTo("FAILED");
    }

    // --- helpers --------------------------------------------------------------------------------------------

    private static StepResult result(ScanRunView run, StepName name) {
        return run.steps().stream().filter(s -> s.name() == name).findFirst().orElseThrow().result();
    }

    private static LocalDate today() {
        return LocalDate.now(IST);
    }

    private String sms(long rupees) {
        return sms(rupees, "Scan Stall " + tag);
    }

    private String sms(long rupees, String payee) {
        String ref = "6" + String.format("%011d", ThreadLocalRandom.current().nextLong(100_000_000_000L));
        String body = "Dear UPI user A/C X4400 debited by " + rupees + ".0 on date "
                + today().format(DateTimeFormatter.ofPattern("ddMMMyy", Locale.ENGLISH)) + " trf to " + payee
                + " Refno " + ref + ". If not u? call 1800000000. -SBI";
        long ms = System.currentTimeMillis();
        String id = SmsId.of("VM-SBIUPI-S", body, ms);
        jdbc.update("INSERT INTO raw_message (id, source, sender, body, received_at, status) VALUES (?, 'SMS', ?, ?, ?, 'NEW')",
                id, "VM-SBIUPI-S", body, new Timestamp(ms));
        return id;
    }

    private UUID investment(long paise, LocalDate start) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO investment (id, name, type, amount_paise, frequency, start_date, tracked_from)
                VALUES (?, ?, 'SIP', ?, 'ONE_TIME', ?, ?)""", id, "Scan " + tag, paise, start, start);
        return id;
    }

    private void instalment(UUID investment, LocalDate due, long paise) {
        jdbc.update("INSERT INTO instalment (id, investment_id, due_date, expected_paise) VALUES (?, ?, ?, ?)",
                UUID.randomUUID(), investment, due, paise);
    }

    record Sent(String token, String title, String body) {
    }

    static class FakeMail implements MailScan {
        State state;
        boolean failing;
        int fetches;

        void reset() {
            state = new State(SourceMode.SMS_ONLY, MailStatus.DISCONNECTED, null);
            failing = false;
            fetches = 0;
        }

        @Override
        public State state() {
            return state;
        }

        @Override
        public void fetch() {
            fetches++;
            if (failing) {
                throw new IllegalStateException("mailbox down");
            }
        }
    }

    static class FakePush implements PushSender {
        private final List<Sent> sent = new ArrayList<>();
        String gone;

        void reset() {
            sent.clear();
            gone = null;
        }

        List<Sent> to(String token) {
            return sent.stream().filter(s -> s.token().equals(token)).toList();
        }

        @Override
        public boolean configured() {
            return true;
        }

        @Override
        public Outcome send(String token, String title, String body) {
            if (token.equals(gone)) {
                return Outcome.TOKEN_GONE;
            }
            sent.add(new Sent(token, title, body));
            return Outcome.SENT;
        }
    }

    @TestConfiguration
    static class Fakes {
        @Bean
        @Primary
        FakeMail fakeMail() {
            FakeMail m = new FakeMail();
            m.reset();
            return m;
        }

        @Bean
        @Primary
        FakePush fakePush() {
            return new FakePush();
        }
    }
}
