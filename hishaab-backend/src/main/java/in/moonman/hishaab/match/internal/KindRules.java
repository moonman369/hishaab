package in.moonman.hishaab.match.internal;

import in.moonman.hishaab.parse.ParsedMessage.Bank;
import java.time.Duration;
import java.util.Collection;
import java.util.Locale;
import java.util.regex.Pattern;

/** SPEC-032 text hints and windows. Pure. Text is the lowercased bodies of a transaction's evidence. */
final class KindRules {

    static final Duration CC_PAYMENT_WINDOW = Duration.ofHours(72);
    static final Duration TRANSFER_WINDOW = Duration.ofHours(24);
    static final Duration REVERSAL_WINDOW = Duration.ofDays(30);
    static final Duration REFUND_WINDOW = Duration.ofDays(60);

    private static final Pattern CARD_HINT = Pattern.compile("card|cc payment|billdesk");
    private static final Pattern REVERSAL_WORDS = Pattern.compile(
            "\\brevers(?:al|ed)\\b|\\brefund of failed\\b|\\bfailed\\b[^.]{0,60}\\b(?:refund(?:ed)?|reversal|reversed)\\b");
    private static final Pattern REFUND_WORDS = Pattern.compile("\\brefund(?:ed)?\\b");
    private static final Pattern AXIS_WORDS = Pattern.compile("\\baxis\\b|\\butib");
    private static final Pattern SBI_WORDS = Pattern.compile("\\bsbi\\b|\\bsbin|state bank of india");

    private KindRules() {
    }

    /** R-032-1: either text mentions the card/biller, or the card's last 4 (incl. aliases). */
    static boolean mentionsCard(String text, Collection<String> cardNumbers) {
        return CARD_HINT.matcher(text).find() || cardNumbers.stream().anyMatch(text::contains);
    }

    /** R-032-3 (no ref): the credit's text says it reverses a failed/earlier debit. */
    static boolean saysReversal(String text) {
        return REVERSAL_WORDS.matcher(text).find();
    }

    /** R-032-4. */
    static boolean saysRefund(String text) {
        return REFUND_WORDS.matcher(text).find() && !saysReversal(text);
    }

    /**
     * Own-transfer hint: the text names the OTHER account's bank or one of its numbers. Required for an automatic
     * TRANSFER; without it the pair is only a question (H-9: a coincidence would otherwise hide real spend).
     */
    static boolean mentionsOtherAccount(String text, Bank otherBank, Collection<String> otherNumbers) {
        Pattern bankWords = otherBank == Bank.AXIS ? AXIS_WORDS : SBI_WORDS;
        return bankWords.matcher(text).find() || otherNumbers.stream().anyMatch(n -> text.contains("x" + n)
                || text.contains(" " + n) || text.contains("/" + n));
    }

    static String normalise(String text) {
        return text == null ? "" : text.toLowerCase(Locale.ROOT);
    }
}
