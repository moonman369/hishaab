package in.moonman.hishaab.mail.internal;

import in.moonman.hishaab.mail.MailScan;
import org.springframework.stereotype.Component;

/** SMS-only mode (R-020-6): no connection, no network call. SPEC-020 replaces it. */
@Component
class NoMail implements MailScan {

    @Override
    public State state() {
        return new State(SourceMode.SMS_ONLY, MailStatus.DISCONNECTED, null);
    }

    @Override
    public void fetch() {
        throw new IllegalStateException("mail is not connected");
    }
}
