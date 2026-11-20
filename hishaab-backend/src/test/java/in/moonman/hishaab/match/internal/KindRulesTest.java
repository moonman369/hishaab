package in.moonman.hishaab.match.internal;

import static org.assertj.core.api.Assertions.assertThat;

import in.moonman.hishaab.parse.ParsedMessage.Bank;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** SPEC-032 text hints. */
class KindRulesTest {

    @Test
    void cardHints() {
        assertThat(KindRules.mentionsCard("payment of inr 12000 has been received towards your axis bank credit card", List.of()))
                .isTrue();
        assertThat(KindRules.mentionsCard("trf to billdesk payments", List.of())).isTrue();
        assertThat(KindRules.mentionsCard("debited for xx6604", List.of("6604"))).isTrue();
        assertThat(KindRules.mentionsCard("debited by 100 trf to ravi", List.of("6604"))).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"rs 250 credited as reversal of upi txn", "amount reversed to your a/c",
            "refund of failed txn credited", "your failed transaction of rs 250 has been refunded"})
    void reversalWords(String text) {
        assertThat(KindRules.saysReversal(text)).isTrue();
        assertThat(KindRules.saysRefund(text)).isFalse();
    }

    @Test
    void refundWords() {
        assertThat(KindRules.saysRefund("inr 400.00 credited upi/p2m/1/shop refund for your order")).isTrue();
        assertThat(KindRules.saysRefund("inr 400.00 credited upi/p2m/1/shop")).isFalse();
    }

    @Test
    void otherAccountHints() {
        assertThat(KindRules.mentionsOtherAccount("upi/p2a/1/asha rao/sbin/trf", Bank.SBI, List.of())).isTrue();
        assertThat(KindRules.mentionsOtherAccount("transfer from asha rao", Bank.AXIS, List.of())).isFalse();
        assertThat(KindRules.mentionsOtherAccount("neft to a/c xx7311", Bank.AXIS, List.of("7311"))).isTrue();
        assertThat(KindRules.mentionsOtherAccount("utib0001234 transfer", Bank.AXIS, List.of())).isTrue();
        assertThat(KindRules.mentionsOtherAccount("paid 7311 rupees", Bank.SBI, List.of("9999"))).isFalse();
    }
}
