package in.moonman.hishaab.classify.internal;

import static org.assertj.core.api.Assertions.assertThat;

import in.moonman.hishaab.classify.MessageClass;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Backend half of the phone's upload-filter contract (mobile SPEC-M021, task B-1). The vectors in
 * {@code contract/sms-filter-vectors.json} are also read by the Android sync-core tests.
 *
 * <p>When the classifier changes, this test fails until the vectors (and, if needed, the phone's
 * {@code filter-rules.json}) are updated: that is the drift check between the two sides.
 */
class SmsFilterVectorsTest {

    private static final RuleBasedClassifier CLASSIFIER = new RuleBasedClassifier();

    /** Classes the backend counts: the phone must never drop these for their content (R-M021-6). */
    private static final Set<String> COUNTED = Set.of(
            MessageClass.TRANSACTION.name(), MessageClass.INVESTMENT_CONFIRMATION.name(), MessageClass.FAILED_TXN.name());

    /** Drops about the content. Sender/shape drops (NOT_TICKED, NOT_A_SENDER_ID, …) are the user's choice. */
    private static final Set<String> CONTENT_REASONS = Set.of("OTP", "PROMO", "NO_MONEY");

    static List<JsonNode> vectors() throws IOException {
        try (InputStream in = SmsFilterVectorsTest.class.getResourceAsStream("/contract/sms-filter-vectors.json")) {
            JsonNode doc = JsonMapper.builder().build().readTree(in);
            return doc.path("vectors").values().stream().toList();
        }
    }

    static Stream<JsonNode> vectorStream() throws IOException {
        return vectors().stream();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("vectorStream")
    void backendClassMatches(JsonNode v) {
        MessageClass actual = CLASSIFIER.classify(v.path("sender").asString(), v.path("body").asString()).messageClass();

        assertThat(actual.name()).as(v.path("name").asString()).isEqualTo(v.path("backendClass").asString());
    }

    @Test
    void safetyInvariantNoContentDropIsCountedByTheBackend() throws IOException {
        List<String> offenders = vectors().stream()
                .filter(v -> "DROP".equals(v.path("expectedDecision").asString()))
                .filter(v -> CONTENT_REASONS.contains(v.path("expectedReason").asString()))
                .filter(v -> COUNTED.contains(v.path("backendClass").asString()))
                .map(v -> v.path("name").asString())
                .toList();

        assertThat(offenders).isEmpty();
    }

    @Test
    void vectorsAreWellFormed() throws IOException {
        List<JsonNode> vs = vectors();
        assertThat(vs).hasSizeGreaterThanOrEqualTo(19);
        assertThat(vs.stream().map(v -> v.path("name").asString()).distinct().count()).isEqualTo(vs.size());
        for (JsonNode v : vs) {
            String decision = v.path("expectedDecision").asString();
            assertThat(decision).isIn("UPLOAD", "DROP");
            assertThat(v.path("expectedReason").isNull()).as(v.path("name").asString()).isEqualTo("UPLOAD".equals(decision));
            assertThat(MessageClass.valueOf(v.path("backendClass").asString())).isNotNull();
        }
    }
}
