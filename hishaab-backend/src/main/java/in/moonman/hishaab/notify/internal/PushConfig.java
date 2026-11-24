package in.moonman.hishaab.notify.internal;

import com.google.auth.oauth2.GoogleCredentials;
import com.google.firebase.FirebaseApp;
import com.google.firebase.FirebaseOptions;
import com.google.firebase.messaging.FirebaseMessaging;
import com.google.firebase.messaging.FirebaseMessagingException;
import com.google.firebase.messaging.Message;
import com.google.firebase.messaging.MessagingErrorCode;
import com.google.firebase.messaging.Notification;
import in.moonman.hishaab.notify.PushSender;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Firebase when {@code HISHAAB_FIREBASE_CREDENTIALS} names a service-account file; otherwise push is off. */
@Configuration
class PushConfig {

    private static final Logger log = LoggerFactory.getLogger(PushConfig.class);

    @Bean
    PushSender pushSender(@Value("${hishaab.push.firebase-credentials:}") String credentials) throws IOException {
        if (credentials.isBlank()) {
            log.info("event=push_off reason=HISHAAB_FIREBASE_CREDENTIALS_not_set");
            return new Off();
        }
        try (InputStream in = Files.newInputStream(Path.of(credentials.strip()))) {
            FirebaseOptions options = FirebaseOptions.builder().setCredentials(GoogleCredentials.fromStream(in))
                    .setConnectTimeout(10_000).setReadTimeout(10_000).build();
            return new Firebase(FirebaseMessaging.getInstance(
                    FirebaseApp.initializeApp(options, "hishaab-" + UUID.randomUUID())));
        }
    }

    private record Off() implements PushSender {
        @Override
        public boolean configured() {
            return false;
        }

        @Override
        public Outcome send(String token, String title, String body) {
            throw new IllegalStateException("push is not configured");
        }
    }

    private record Firebase(FirebaseMessaging messaging) implements PushSender {
        @Override
        public boolean configured() {
            return true;
        }

        @Override
        public Outcome send(String token, String title, String body) {
            try {
                messaging.send(Message.builder().setToken(token)
                        .setNotification(Notification.builder().setTitle(title).setBody(body).build()).build());
                return Outcome.SENT;
            } catch (FirebaseMessagingException e) {
                if (e.getMessagingErrorCode() == MessagingErrorCode.UNREGISTERED) {
                    return Outcome.TOKEN_GONE;
                }
                throw new IllegalStateException("push failed: " + e.getMessagingErrorCode()); // no token in it (H-6)
            }
        }
    }
}
