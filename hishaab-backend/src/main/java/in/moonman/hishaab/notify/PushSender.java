package in.moonman.hishaab.notify;

/** Sends one push to one device token. Never log tokens (H-6). */
public interface PushSender {

    enum Outcome { SENT, TOKEN_GONE }

    /** False while no push service is configured: nothing is sent. */
    boolean configured();

    /** @throws RuntimeException if the push could not be delivered */
    Outcome send(String token, String title, String body);
}
