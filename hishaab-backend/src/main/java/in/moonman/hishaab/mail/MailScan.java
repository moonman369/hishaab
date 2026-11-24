package in.moonman.hishaab.mail;

import java.time.Instant;

/** What a scan and the summary need from mail. SMS-only until Gmail is built and connected (SPEC-020). */
public interface MailScan {

    enum SourceMode { SMS_ONLY, SMS_AND_EMAIL }

    enum MailStatus { DISCONNECTED, CONNECTED, ERROR, REAUTH_REQUIRED }

    record State(SourceMode mode, MailStatus status, Instant lastFetchAt) {
    }

    State state();

    /** Fetches new mail. Only called while {@link MailStatus#CONNECTED} (R-036-2). */
    void fetch();
}
