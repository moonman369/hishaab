package in.moonman.hishaab.report.internal;

import in.moonman.hishaab.mail.MailScan.MailStatus;
import in.moonman.hishaab.mail.MailScan.SourceMode;
import in.moonman.hishaab.report.ScanService.Report;
import java.util.ArrayList;
import java.util.List;

/** R-036-5, pure: the push body. Counts and one total only; no merchant or fund names. */
final class PushText {

    static final String TITLE = "Hishaab daily scan";
    static final String PROBLEM = "Scan had problems \u2014 open Sync status";

    private PushText() {
    }

    static String body(Report r) {
        List<String> parts = new ArrayList<>();
        parts.add((r.smsIn() + r.emailsIn()) + " new");
        parts.add(rupees(r.spentPaise()) + " spent");
        if (r.investments() != null) {
            if (r.investments().confirmed().count() > 0) {
                parts.add(r.investments().confirmed().count() + " SIP confirmed");
            }
            if (r.investments().missed().count() > 0) {
                parts.add(r.investments().missed().count() + " SIP missed");
            }
        }
        parts.add(r.openReviewCount() + " need review");
        parts.add(mode(r));
        return String.join(" \u00b7 ", parts);
    }

    private static String mode(Report r) {
        if (r.mode() == SourceMode.SMS_ONLY) {
            return "SMS only";
        }
        return r.mailStatus() == MailStatus.CONNECTED ? "SMS + email" : "email needs reconnect";
    }

    /** Whole rupees (half up) with Indian grouping: 12345678 paise -> \u20b91,23,457. */
    static String rupees(long paise) {
        long rupees = (Math.abs(paise) + 50) / 100;
        String digits = Long.toString(rupees);
        if (digits.length() > 3) {
            String head = digits.substring(0, digits.length() - 3).replaceAll("(?<=\\d)(?=(\\d\\d)+$)", ",");
            digits = head + "," + digits.substring(digits.length() - 3);
        }
        return (paise < 0 && rupees > 0 ? "-" : "") + "\u20b9" + digits;
    }
}
