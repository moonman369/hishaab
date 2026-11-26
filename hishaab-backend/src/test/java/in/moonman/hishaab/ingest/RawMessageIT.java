package in.moonman.hishaab.ingest;

import static org.assertj.core.api.Assertions.assertThat;

import in.moonman.hishaab.support.IntegrationTest;
import java.net.http.HttpResponse;
import java.sql.Timestamp;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** G1: a review card can show the message it asks about. */
class RawMessageIT extends IntegrationTest {

    @Autowired
    ProcessingService processing;

    @Test
    void anUnreadableMessageIsShownExactlyAsStored() {
        String body = "INR 999.00 sent via a new format " + UUID.randomUUID() + "\nline two";
        long ms = System.currentTimeMillis();
        String id = SmsId.of("VM-NEWBNK-S", body, ms);
        jdbc.update("INSERT INTO raw_message (id, source, sender, body, received_at, status) VALUES (?, 'SMS', ?, ?, ?, 'NEW')",
                id, "VM-NEWBNK-S", body, new Timestamp(ms));
        processing.processPending();
        String reviewId = jdbc.queryForObject("SELECT id::text FROM review_item WHERE raw_message_id = ? AND type = 'UNPARSED'",
                String.class, id);

        String fromCard = json(getAuthenticated("/api/v1/review/" + reviewId)).path("payload").path("rawMessageId").asString();
        HttpResponse<String> message = getAuthenticated("/api/v1/raw-messages/" + fromCard);

        assertThat(message.statusCode()).as(message.body()).isEqualTo(200);
        assertThat(json(message).path("body").asString()).isEqualTo(body);
        assertThat(json(message).path("sender").asString()).isEqualTo("VM-NEWBNK-S");
        assertThat(json(message).path("status").asString()).isEqualTo("CLASSIFIED");
    }

    @Test
    void unknownIdsAre404AndDevicesCannotRead() {
        HttpResponse<String> missing = getAuthenticated("/api/v1/raw-messages/nope");
        assertThat(missing.statusCode()).isEqualTo(404);
        assertThat(json(missing).path("code").asString()).isEqualTo("RAW_MESSAGE_NOT_FOUND");
        assertThat(get("/api/v1/raw-messages/nope").statusCode()).isEqualTo(401);
        String token = json(postJsonAuthenticated("/api/v1/devices", "{\"name\":\"reader\"}")).path("deviceToken").asString();
        assertThat(send(request("/api/v1/raw-messages/nope").header("Authorization", "Bearer " + token).GET().build())
                .statusCode()).isEqualTo(403);
    }
}
