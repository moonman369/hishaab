package in.moonman.hishaab.match;

import static org.assertj.core.api.Assertions.assertThat;

import in.moonman.hishaab.ingest.ProcessingService;
import in.moonman.hishaab.ingest.SmsId;
import in.moonman.hishaab.parse.ParsedMessage.RecordType;
import in.moonman.hishaab.parse.RecordParsed;
import in.moonman.hishaab.shared.Ids;
import in.moonman.hishaab.support.IntegrationTest;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Import;
import org.springframework.context.event.EventListener;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * SPEC-031 scenarios through the real pipeline (classify → parse → match). Bodies are synthetic copies of the
 * Axis SMS/email shapes (HLD D-25). Each test uses its own account number (9xxx) and amount, so tests cannot match
 * each other in the shared database.
 */
@Import(MatcherIT.Recorder.class)
class MatcherIT extends IntegrationTest {

    private static final AtomicInteger NEXT_ACCOUNT = new AtomicInteger(9000 + ThreadLocalRandom.current().nextInt(300));
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final LocalDateTime DAY = LocalDateTime.of(2026, 11, 15, 10, 0);

    @Autowired
    ProcessingService processing;

    @Autowired
    AccountService accounts;

    @Autowired
    ApplicationEventPublisher events;

    @Autowired
    TransactionTemplate tx;

    @Autowired
    Recorder recorder;

    private String acct;
    private String amount;
    private String tag;

    @BeforeEach
    void setUp() {
        acct = String.valueOf(NEXT_ACCOUNT.getAndIncrement());
        amount = (1000 + ThreadLocalRandom.current().nextInt(90_000)) + "." + String.format("%02d",
                ThreadLocalRandom.current().nextInt(100));
        tag = UUID.randomUUID().toString().replace("-", "").substring(0, 10).toUpperCase();
        recorder.clear();
    }

    // --- AC-031-1 / AC-031-2 / AC-031-3 ----------------------------------------------------------------

    @Test
    void AC_031_01_smsThenEmailWithTheSameRefIsOneTransactionWithTwoProofs() {
        String ref = ref();
        sms(upiSms(ref, at(0)), at(0).plusSeconds(10));
        email(upiEmail(ref, at(0)), at(20));

        processing.processPending();

        assertThat(transactions()).hasSize(1);
        assertThat(evidenceMethods()).containsExactlyInAnyOrder("FIRST", "REF");
    }

    @Test
    void AC_031_02_emailFortyMinutesLaterWithoutRefMatchesByWindow() {
        sms(creditSms(at(0)), at(0).plusSeconds(10));
        email(creditEmail(at(40), null), at(41));

        processing.processPending();

        assertThat(transactions()).hasSize(1);
        assertThat(evidenceMethods()).containsExactlyInAnyOrder("FIRST", "WINDOW");
    }

    @Test
    void AC_031_03_emailFiveHoursLaterIsEmailOnlyNotASecondTransaction() {
        sms(creditSms(at(0)), at(0).plusSeconds(10));
        String emailId = email(creditEmail(at(300), null), at(301));

        processing.processPending();

        assertThat(transactions()).hasSize(1);
        assertThat(openReviewTypes(emailId)).containsExactly("EMAIL_ONLY");
    }

    // --- AC-031-4 / AC-031-5 / AC-031-6 ----------------------------------------------------------------

    @Test
    void AC_031_04_twoLookAlikeSmsTwoMinutesApartAreTwoTransactions() {
        sms(cardDebitSms(at(0)), at(0).plusSeconds(5));
        sms(cardDebitSms(at(2)), at(2).plusSeconds(5));

        processing.processPending();

        assertThat(transactions()).hasSize(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM review_item r JOIN transaction t ON t.id = r.transaction_id "
                + "JOIN account a ON a.id = t.account_id WHERE a.last4 = ?", Integer.class, acct)).isZero();
    }

    @Test
    void AC_031_05_emailWithTwoSmsCandidatesCreatesNothingAndAsks() {
        sms(creditSms(at(0)), at(0).plusSeconds(5));
        sms(creditSms(at(5)), at(5).plusSeconds(5));
        String emailId = email(creditEmail(at(30), null), at(31));

        processing.processPending();

        assertThat(transactions()).hasSize(2);
        assertThat(openReviewTypes(emailId)).containsExactly("AMBIGUOUS_MATCH");
        Map<String, Object> item = jdbc.queryForMap("SELECT payload::text AS p FROM review_item WHERE raw_message_id = ?",
                emailId);
        assertThat(JSON.readTree((String) item.get("p")).path("candidateIds").size()).isEqualTo(2);
    }

    @Test
    void AC_031_06_emailFillsTheMissingRefAndNothingElse() {
        sms(creditSms(at(0)), at(0).plusSeconds(5));
        processing.processPending();
        Map<String, Object> before = jdbc.queryForMap(txnSql(), acct);
        String ref = ref();
        email(creditEmail(at(30), ref), at(31));

        processing.processPending();

        Map<String, Object> after = jdbc.queryForMap(txnSql(), acct);
        assertThat(after.get("ref_no")).isEqualTo(ref);
        assertThat(before.get("ref_no")).isNull();
        for (String field : List.of("id", "amount_paise", "direction", "txn_time", "account_id", "merchant_id", "kind",
                "status")) {
            assertThat(after.get(field)).as(field).isEqualTo(before.get(field));
        }
    }

    // --- AC-031-7 ---------------------------------------------------------------------------------------

    @Test
    void AC_031_07_sameRecordMatchedTwiceKeepsOneEvidenceRow() {
        String smsId = sms(upiSms(ref(), at(0)), at(0).plusSeconds(10));
        processing.processPending();
        UUID recordId = jdbc.queryForObject("SELECT id FROM parsed_record WHERE raw_message_id = ?", UUID.class, smsId);

        tx.executeWithoutResult(s -> events.publishEvent(new RecordParsed(recordId, smsId, RecordType.TRANSACTION)));

        assertThat(jdbc.queryForObject("SELECT count(*) FROM transaction_evidence WHERE parsed_record_id = ?",
                Integer.class, recordId)).isEqualTo(1);
        assertThat(transactions()).hasSize(1);
    }

    // --- AC-031-8 / AC-031-9 (email-only and email-first) ------------------------------------------------

    @Test
    void AC_031_08_emailOnlyPaymentCreatesNoTransactionButAQuestion() {
        String emailId = email(upiEmail(ref(), at(0)), at(1));

        processing.processPending();

        assertThat(transactions()).isEmpty();
        assertThat(openReviewTypes(emailId)).containsExactly("EMAIL_ONLY");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM account WHERE bank = 'AXIS' AND last4 = ?", Integer.class,
                acct)).as("an email must not even create an account").isZero();
    }

    @Test
    void AC_031_09_emailFirstThenItsSmsAttachesAndClosesTheQuestion() {
        String ref = ref();
        String emailId = email(upiEmail(ref, at(0)), at(1));
        processing.processPending();
        assertThat(openReviewTypes(emailId)).containsExactly("EMAIL_ONLY");

        sms(upiSms(ref, at(0)), at(30));
        processing.processPending();

        assertThat(transactions()).hasSize(1);
        assertThat(evidenceMethods()).containsExactlyInAnyOrder("FIRST", "REF");
        assertThat(openReviewTypes(emailId)).isEmpty();
        assertThat(jdbc.queryForObject("SELECT status FROM review_item WHERE raw_message_id = ?", String.class, emailId))
                .isEqualTo("AUTO_CLOSED");
    }

    // --- AC-031-10 / R-031-6 / R-031-8 ------------------------------------------------------------------

    @Test
    void AC_031_10_smsOnlyGivesConfirmedTransactionsWithKindsAndMerchants() {
        sms(upiSms(ref(), at(0)), at(0).plusSeconds(5));
        sms(cardDebitSms(at(10)), at(10).plusSeconds(5));
        sms(creditSms(at(20)), at(20).plusSeconds(5));

        processing.processPending();

        List<Map<String, Object>> txns = transactions();
        assertThat(txns).hasSize(3).allSatisfy(t -> {
            assertThat(t.get("status")).isEqualTo("CONFIRMED");
            assertThat(t.get("merchant_id")).isNotNull();
        });
        assertThat(txns).extracting(t -> t.get("kind")).containsExactlyInAnyOrder("SPEND", "SPEND", "INCOME");
        List<Object> ownIds = txns.stream().map(t -> t.get("id")).toList();
        assertThat(recorder.created).extracting(TransactionCreated::transactionId)
                .filteredOn(ownIds::contains).hasSize(3);
    }

    @Test
    void R_031_8_fundHouseAllotmentNeverBecomesATransaction() {
        String id = sms("Your Purchase of Rs." + amount + " for folio 7000123/38 in Beta Small Cap Fund-Reg-Growth is "
                + "processed at NAV 50.357 - Team Beta MF #" + tag, "VK-BETAMF-S", at(0));

        processing.processPending();

        assertThat(jdbc.queryForObject("SELECT status FROM raw_message WHERE id = ?", String.class, id)).isEqualTo("PARSED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM transaction_evidence e JOIN parsed_record p "
                + "ON p.id = e.parsed_record_id WHERE p.raw_message_id = ?", Integer.class, id)).isZero();
    }

    @Test
    void sameRefWithADifferentAmountIsAQuestion() {
        String ref = ref();
        sms(upiSms(ref, at(0)), at(0).plusSeconds(5));
        String other = sms(upiSms(ref, at(1)).replace("INR " + amount, "INR 1.00"), at(1).plusSeconds(5));

        processing.processPending();

        assertThat(transactions()).hasSize(1);
        assertThat(openReviewTypes(other)).containsExactly("AMBIGUOUS_MATCH");
    }

    // --- AC-031-11 / reprocessing ------------------------------------------------------------------------

    @Test
    void AC_031_11_accountMergeMovesTransactions() {
        sms(upiSms(ref(), at(0)), at(0).plusSeconds(5));
        processing.processPending();
        UUID from = accounts.find(in.moonman.hishaab.parse.ParsedMessage.Bank.AXIS, acct).orElseThrow().id();
        String intoNumber = String.valueOf(NEXT_ACCOUNT.getAndIncrement());
        UUID into = accounts.resolve(in.moonman.hishaab.parse.ParsedMessage.Bank.AXIS, intoNumber,
                in.moonman.hishaab.parse.ParsedMessage.AccountType.SAVINGS).orElseThrow().id();
        long totalBefore = jdbc.queryForObject("SELECT coalesce(sum(amount_paise),0) FROM transaction WHERE account_id IN (?, ?)",
                Long.class, from, into);

        accounts.merge(from, into, AccountService.AliasKind.DEBIT_CARD);

        assertThat(jdbc.queryForObject("SELECT count(*) FROM transaction WHERE account_id = ?", Integer.class, into))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT coalesce(sum(amount_paise),0) FROM transaction WHERE account_id = ?",
                Long.class, into)).isEqualTo(totalBefore);
    }

    @Test
    void R_015_7_reprocessingTheSmsKeepsOneTransactionAndItsEmailProof() {
        String ref = ref();
        String smsId = sms(upiSms(ref, at(0)), at(0).plusSeconds(10));
        email(upiEmail(ref, at(0)), at(20));
        processing.processPending();

        processing.reprocess(smsId);

        assertThat(transactions()).hasSize(1);
        assertThat(evidenceMethods()).hasSize(2);
    }

    // --- helpers -----------------------------------------------------------------------------------------

    private LocalDateTime at(int minutes) {
        return DAY.plusMinutes(minutes);
    }

    private String ref() {
        return "6" + String.format("%011d", ThreadLocalRandom.current().nextLong(100_000_000_000L));
    }

    private static String dmy2(LocalDateTime t) {
        return t.format(DateTimeFormatter.ofPattern("dd-MM-yy"));
    }

    private static String dmy4(LocalDateTime t) {
        return t.format(DateTimeFormatter.ofPattern("dd-MM-yyyy"));
    }

    private static String hms(LocalDateTime t) {
        return t.format(DateTimeFormatter.ofPattern("HH:mm:ss"));
    }

    private String upiSms(String ref, LocalDateTime t) {
        return "INR " + amount + " debited\nA/c no. XX" + acct + "\n" + dmy2(t) + ", " + hms(t) + "\nUPI/P2M/" + ref
                + "/SHOP " + tag + "\nNot you? SMS BLOCKUPI Cust ID to 919000000000\nAxis Bank";
    }

    private String upiEmail(String ref, LocalDateTime t) {
        return "INR " + amount + " was debited from your A/c no. XX" + acct + ".\n\n" + dmy4(t)
                + "\n\nDear Customer,\n\nHere's the summary of your transaction:\n\nAmount Debited:\nINR " + amount
                + "\n\nAccount Number:\nXX" + acct + "\n\nDate & Time:\n" + dmy2(t) + ", " + hms(t)
                + " IST\n\nTransaction Info:\nUPI/P2M/" + ref + "/SHOP " + tag + "\n\nAlways open to help you.";
    }

    private String creditSms(LocalDateTime t) {
        return "INR " + amount + " credited to Axis Bank A/c XX" + acct + " on " + dmy2(t) + " at " + hms(t)
                + " IST. Ref: ACH-CR-" + tag + ".View bal: https://example.invalid/b/x";
    }

    private String creditEmail(LocalDateTime t, String ref) {
        return "Credit transaction alert for Axis Bank A/c\n\nDear Customer,\n\nWe wish to inform you that your A/c no. XX"
                + acct + " has been credited with INR " + amount + " on " + dmy4(t) + " at " + hms(t) + " IST by ACHCR"
                + (ref == null ? "." : "/" + ref + "/x.") + "\n\nAlways open to help you.";
    }

    private String cardDebitSms(LocalDateTime t) {
        return "INR " + amount + " debited from A/c no. XX20" + acct + " on STORE " + tag + "  " + dmy4(t) + " "
                + hms(t) + " IST. Avl bal: INR 1000.00. Not you? SMS BLOCKCARD XX0000 to +919000000000 - Axis Bank";
    }

    private String sms(String body, LocalDateTime receivedAt) {
        return sms(body, "AX-AXISBK-S", receivedAt);
    }

    private String sms(String body, String sender, LocalDateTime receivedAt) {
        long ms = receivedAt.atZone(IST).toInstant().toEpochMilli();
        String id = SmsId.of(sender, body, ms);
        insertRaw(id, "SMS", sender, body, ms);
        return id;
    }

    private String email(String body, LocalDateTime receivedAt) {
        String id = "gmail:" + Ids.newId();
        insertRaw(id, "EMAIL", "alerts@axis.bank.in", body, receivedAt.atZone(IST).toInstant().toEpochMilli());
        return id;
    }

    private void insertRaw(String id, String source, String sender, String body, long receivedAtMs) {
        jdbc.update("INSERT INTO raw_message (id, source, sender, body, received_at, status) VALUES (?, ?, ?, ?, ?, 'NEW')",
                id, source, sender, body, new Timestamp(receivedAtMs));
    }

    private static String txnSql() {
        return "SELECT t.* FROM transaction t JOIN account a ON a.id = t.account_id WHERE a.bank = 'AXIS' AND a.last4 = ?";
    }

    private List<Map<String, Object>> transactions() {
        return jdbc.queryForList(txnSql(), acct);
    }

    private List<String> evidenceMethods() {
        return jdbc.queryForList("""
                SELECT e.match_method FROM transaction_evidence e JOIN transaction t ON t.id = e.transaction_id
                JOIN account a ON a.id = t.account_id WHERE a.bank = 'AXIS' AND a.last4 = ?""", String.class, acct);
    }

    private List<String> openReviewTypes(String rawMessageId) {
        return jdbc.queryForList("SELECT type FROM review_item WHERE raw_message_id = ? AND status = 'OPEN'",
                String.class, rawMessageId);
    }

    @TestConfiguration
    static class Recorder {
        final List<TransactionCreated> created = new CopyOnWriteArrayList<>();

        void clear() {
            created.clear();
        }

        @EventListener
        void on(TransactionCreated e) {
            created.add(e);
        }
    }
}
