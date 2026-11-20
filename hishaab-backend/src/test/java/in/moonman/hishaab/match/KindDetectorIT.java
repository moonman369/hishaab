package in.moonman.hishaab.match;

import static org.assertj.core.api.Assertions.assertThat;

import in.moonman.hishaab.ingest.ProcessingService;
import in.moonman.hishaab.ingest.SmsId;
import in.moonman.hishaab.support.IntegrationTest;
import java.net.http.HttpResponse;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * SPEC-032 through the real pipeline. Synthetic Axis/SBI shapes (HLD D-25). Each test uses fresh account numbers
 * (74xx–77xx) and a random amount, so tests cannot pair with each other in the shared database.
 */
class KindDetectorIT extends IntegrationTest {

    private static final AtomicInteger NEXT = new AtomicInteger(7400 + ThreadLocalRandom.current().nextInt(300));
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final LocalDateTime DAY = LocalDateTime.of(2026, 11, 17, 10, 0);

    @Autowired
    ProcessingService processing;

    private String axis;
    private String sbi;
    private String card;
    private long rupees;
    private String tag;

    @BeforeEach
    void setUp() {
        axis = String.valueOf(NEXT.getAndIncrement());
        sbi = String.valueOf(NEXT.getAndIncrement());
        card = String.valueOf(NEXT.getAndIncrement());
        rupees = 2_000 + ThreadLocalRandom.current().nextInt(80_000);
        tag = UUID.randomUUID().toString().substring(0, 6).toUpperCase(Locale.ROOT);
    }

    // --- AC-032-1 / AC-032-4: card bill payment -----------------------------------------------------------

    @Test
    void AC_032_01_savingsDebitAndCardCreditAreOneCardPayment() {
        String debit = sms("VM-SBIUPI-S", sbiDebit(rupees, ref(), "AXIS CC PAYMENT"), at(0));
        String credit = sms("AX-AXISBK-S", cardPaymentReceived(rupees, at(24 * 60)), at(24 * 60));

        processing.processPending();

        Map<String, Object> d = txnOf(debit);
        Map<String, Object> c = txnOf(credit);
        assertThat(d.get("kind")).isEqualTo("CC_PAYMENT");
        assertThat(c.get("kind")).isEqualTo("CC_PAYMENT");
        assertThat(d.get("linked_txn_id")).isEqualTo(c.get("id"));
        assertThat(c.get("linked_txn_id")).isEqualTo(d.get("id"));
    }

    @Test
    void AC_032_04_twoPossibleCardPaymentPartnersAskAndChangeNothing() {
        String debit1 = sms("VM-SBIUPI-S", sbiDebit(rupees, ref(), "AXIS CC PAYMENT"), at(0));
        String debit2 = sms("VM-SBIUPI-S", sbiDebit(rupees, ref(), "AXIS CARD BILL"), at(60));
        String credit = sms("AX-AXISBK-S", cardPaymentReceived(rupees, at(24 * 60)), at(24 * 60));

        processing.processPending();

        assertThat(txnOf(debit1).get("kind")).isEqualTo("SPEND");
        assertThat(txnOf(debit2).get("kind")).isEqualTo("SPEND");
        assertThat(txnOf(credit).get("kind")).isEqualTo("INCOME");
        Map<String, Object> q = question(credit);
        assertThat(JSON.readTree((String) q.get("payload")).path("candidates").size()).isEqualTo(2);

        // Your answer pairs them, and the rules never undo it (R-032-6).
        UUID chosen = (UUID) txnOf(debit1).get("id");
        HttpResponse<String> answered = postJsonAuthenticated("/api/v1/review/" + q.get("id") + "/resolve",
                "{\"resolution\":{\"kind\":\"CC_PAYMENT\",\"linkTo\":\"" + chosen + "\"}}");
        assertThat(answered.statusCode()).as(answered.body()).isEqualTo(200);
        assertThat(txnOf(credit).get("kind")).isEqualTo("CC_PAYMENT");
        assertThat(txnOf(credit).get("kind_source")).isEqualTo("USER");
        assertThat(txnOf(debit1).get("kind")).isEqualTo("CC_PAYMENT");
        assertThat(txnOf(debit2).get("kind")).isEqualTo("SPEND");
    }

    @Test
    void cardCreditFirstAsksThenItsDebitPairsAndClosesTheQuestion() {
        String credit = sms("AX-AXISBK-S", cardPaymentReceived(rupees, at(24 * 60)), at(24 * 60));
        processing.processPending();
        assertThat(question(credit).get("status")).isEqualTo("OPEN");

        String debit = sms("VM-SBIUPI-S", sbiDebit(rupees, ref(), "AXIS CC PAYMENT"), at(0).plusDays(2)); // late SMS
        processing.processPending();

        assertThat(txnOf(credit).get("kind")).isEqualTo("CC_PAYMENT");
        assertThat(txnOf(debit).get("kind")).isEqualTo("CC_PAYMENT");
        assertThat(question(credit).get("status")).isEqualTo("AUTO_CLOSED");
    }

    // --- AC-032-2: own transfer ---------------------------------------------------------------------------

    @Test
    void AC_032_02_axisToSbiWithABankHintIsATransfer() {
        String ref = ref();
        String debit = sms("AX-AXISBK-S", axisUpi("debited", rupees, ref, "ASHA RAO/SBIN/Trf", at(0)), at(0));
        String credit = sms("AD-SBIINB-S", sbiCredit(rupees, ref, "ASHA RAO"), at(5));

        processing.processPending();

        assertThat(txnOf(debit).get("kind")).isEqualTo("TRANSFER");
        assertThat(txnOf(credit).get("kind")).isEqualTo("TRANSFER");
        assertThat(txnOf(credit).get("status")).isEqualTo("CONFIRMED"); // same UPI ref on both sides is NOT a reversal
    }

    @Test
    void sameAmountOnTwoAccountsWithoutAHintIsOnlyAQuestion() {
        String debit = sms("AX-AXISBK-S", axisUpi("debited", rupees, ref(), "ASHA RAO", at(0)), at(0));
        String credit = sms("AD-SBIINB-S", sbiCredit(rupees, ref(), "ASHA RAO"), at(5));

        processing.processPending();

        assertThat(txnOf(debit).get("kind")).isEqualTo("SPEND");
        assertThat(txnOf(credit).get("kind")).isEqualTo("INCOME");
        assertThat(JSON.readTree((String) question(credit).get("payload")).path("reason").asString())
                .isEqualTo("POSSIBLE_TRANSFER");
    }

    // --- AC-032-3: reversal -------------------------------------------------------------------------------

    @Test
    void AC_032_03_creditWithTheSameRefOnTheSameAccountReversesTheDebit() {
        String ref = ref();
        String debit = sms("AX-AXISBK-S", axisUpi("debited", 250, ref, "SHOP " + tag, at(0)), at(0));
        String credit = sms("AX-AXISBK-S", axisUpi("credited", 250, ref, "SHOP " + tag, at(30)), at(30));

        processing.processPending();

        for (String raw : List.of(debit, credit)) {
            assertThat(txnOf(raw).get("kind")).isEqualTo("REVERSAL");
            assertThat(txnOf(raw).get("status")).isEqualTo("HIDDEN");
        }
    }

    @Test
    void reprocessingOneSideReformsThePair() {
        String ref = ref();
        sms("AX-AXISBK-S", axisUpi("debited", 250, ref, "SHOP " + tag, at(0)), at(0));
        String credit = sms("AX-AXISBK-S", axisUpi("credited", 250, ref, "SHOP " + tag, at(30)), at(30));
        processing.processPending();

        processing.reprocess(credit);

        assertThat(txnOf(credit).get("kind")).isEqualTo("REVERSAL");
        assertThat(txnOf(credit).get("linked_txn_id")).isNotNull();
    }

    // --- R-032-4: refund ----------------------------------------------------------------------------------

    @Test
    void R_032_4_refundLinksToTheEarlierDebitToTheSameMerchant() {
        String debit = sms("AX-AXISBK-S", axisUpi("debited", rupees, ref(), "SHOP " + tag, at(0)), at(0));
        String refund = sms("AX-AXISBK-S", axisUpi("credited", rupees / 2, ref(), "SHOP " + tag + "\nRefund for your order",
                at(2 * 24 * 60)), at(2 * 24 * 60));

        processing.processPending();

        assertThat(txnOf(refund).get("kind")).isEqualTo("REFUND");
        assertThat(txnOf(refund).get("linked_txn_id")).isEqualTo(txnOf(debit).get("id"));
        assertThat(txnOf(debit).get("kind")).isEqualTo("SPEND");
    }

    @Test
    void refundSeenBeforeItsDebitIsSettledWhenTheDebitArrives() {
        String refund = sms("AX-AXISBK-S", axisUpi("credited", rupees / 2, ref(), "SHOP " + tag + "\nRefund for your order",
                at(2 * 24 * 60)), at(2 * 24 * 60));
        processing.processPending();
        assertThat(question(refund).get("status")).isEqualTo("OPEN");

        String debit = sms("AX-AXISBK-S", axisUpi("debited", rupees, ref(), "SHOP " + tag, at(0)), at(3 * 24 * 60));
        processing.processPending();

        assertThat(txnOf(refund).get("kind")).isEqualTo("REFUND");
        assertThat(txnOf(refund).get("linked_txn_id")).isEqualTo(txnOf(debit).get("id"));
        assertThat(question(refund).get("status")).isEqualTo("AUTO_CLOSED");
    }

    // --- R-032-6 / R-032-7 --------------------------------------------------------------------------------

    @Test
    void R_032_6_aKindYouSetIsNeverChangedByTheRules() {
        String credit = sms("AX-AXISBK-S", cardPaymentReceived(rupees, at(24 * 60)), at(24 * 60));
        processing.processPending();
        Map<String, Object> q = question(credit);
        postJsonAuthenticated("/api/v1/review/" + q.get("id") + "/resolve", "{\"resolution\":{\"kind\":\"INCOME\"}}");

        String debit = sms("VM-SBIUPI-S", sbiDebit(rupees, ref(), "AXIS CC PAYMENT"), at(0).plusDays(2));
        processing.processPending();

        assertThat(txnOf(credit).get("kind")).isEqualTo("INCOME");
        assertThat(txnOf(credit).get("kind_source")).isEqualTo("USER");
        assertThat(txnOf(debit).get("kind")).isEqualTo("SPEND");
    }

    @Test
    void R_032_7_investmentIsNeverTouched() {
        String debit = sms("VM-SBIUPI-S", sbiDebit(rupees, ref(), "AXIS CC PAYMENT"), at(0));
        processing.processPending();
        jdbc.update("UPDATE transaction SET kind = 'INVESTMENT' WHERE id = ?", txnOf(debit).get("id"));

        String credit = sms("AX-AXISBK-S", cardPaymentReceived(rupees, at(24 * 60)), at(24 * 60));
        processing.processPending();

        assertThat(txnOf(debit).get("kind")).isEqualTo("INVESTMENT");
        assertThat(txnOf(credit).get("kind")).isEqualTo("INCOME");
    }

    @Test
    void invalidKindAnswerIs400() {
        String credit = sms("AX-AXISBK-S", cardPaymentReceived(rupees, at(24 * 60)), at(24 * 60));
        processing.processPending();
        Object id = question(credit).get("id");

        HttpResponse<String> spendOnCredit = postJsonAuthenticated("/api/v1/review/" + id + "/resolve",
                "{\"resolution\":{\"kind\":\"SPEND\"}}");
        HttpResponse<String> pairWithoutPartner = postJsonAuthenticated("/api/v1/review/" + id + "/resolve",
                "{\"resolution\":{\"kind\":\"CC_PAYMENT\"}}");

        assertThat(json(spendOnCredit).path("code").asString()).isEqualTo("INVALID_RESOLUTION");
        assertThat(json(pairWithoutPartner).path("code").asString()).isEqualTo("INVALID_RESOLUTION");
    }

    // --- helpers --------------------------------------------------------------------------------------------

    private LocalDateTime at(int minutes) {
        return DAY.plusMinutes(minutes);
    }

    private String ref() {
        return "6" + String.format("%011d", ThreadLocalRandom.current().nextLong(100_000_000_000L));
    }

    private String sbiDebit(long amount, String ref, String payee) {
        return "Dear UPI user A/C X" + sbi + " debited by " + amount + ".0 on date "
                + DAY.format(DateTimeFormatter.ofPattern("ddMMMyy", Locale.ENGLISH)) + " trf to " + payee + " " + tag
                + " Refno " + ref + ". If not u? call 1800000000. -SBI";
    }

    private String sbiCredit(long amount, String ref, String payer) {
        return "Dear SBI User, your A/c X" + sbi + "-credited by Rs." + amount + ".00 on "
                + DAY.format(DateTimeFormatter.ofPattern("ddMMMyy", Locale.ENGLISH)) + " transfer from " + payer
                + " Ref No " + ref + " -SBI";
    }

    private String cardPaymentReceived(long amount, LocalDateTime t) {
        return "Payment of INR " + amount + ".00 has been received towards your Axis Bank Credit Card XX" + card + " on "
                + t.format(DateTimeFormatter.ofPattern("dd-MM-yy")) + " - Axis Bank";
    }

    private String axisUpi(String word, long amount, String ref, String who, LocalDateTime t) {
        return "INR " + amount + ".00 " + word + "\nA/c no. XX" + axis + "\n" + t.format(DateTimeFormatter.ofPattern("dd-MM-yy"))
                + ", " + t.format(DateTimeFormatter.ofPattern("HH:mm:ss")) + "\nUPI/P2" + (who.startsWith("SHOP") ? "M" : "A")
                + "/" + ref + "/" + who + "\nNot you? SMS BLOCKUPI Cust ID to 919000000000\nAxis Bank";
    }

    private String sms(String sender, String body, LocalDateTime receivedAt) {
        long ms = receivedAt.atZone(IST).toInstant().toEpochMilli();
        String id = SmsId.of(sender, body, ms);
        jdbc.update("INSERT INTO raw_message (id, source, sender, body, received_at, status) VALUES (?, 'SMS', ?, ?, ?, 'NEW')",
                id, sender, body, new Timestamp(ms));
        return id;
    }

    private Map<String, Object> txnOf(String rawMessageId) {
        return jdbc.queryForMap("""
                SELECT t.* FROM transaction t JOIN transaction_evidence e ON e.transaction_id = t.id
                JOIN parsed_record p ON p.id = e.parsed_record_id WHERE p.raw_message_id = ?""", rawMessageId);
    }

    private Map<String, Object> question(String rawMessageId) {
        return jdbc.queryForMap("SELECT id, status, payload::text AS payload FROM review_item "
                + "WHERE type = 'UNKNOWN_KIND' AND raw_message_id = ?", rawMessageId);
    }
}
