package in.moonman.hishaab.ingest.internal;

import in.moonman.hishaab.parse.ParsedFields;
import in.moonman.hishaab.parse.ParsedMessage.AccountType;
import in.moonman.hishaab.parse.ParsedMessage.Bank;
import in.moonman.hishaab.parse.ParsedMessage.RecordType;
import in.moonman.hishaab.parse.ParsedRecords;
import in.moonman.hishaab.parse.RecordParsed;
import in.moonman.hishaab.review.ReviewResolver;
import in.moonman.hishaab.review.ReviewService.ReviewItemView;
import in.moonman.hishaab.review.ReviewService.ReviewType;
import in.moonman.hishaab.shared.ApiException;
import in.moonman.hishaab.shared.Channel;
import in.moonman.hishaab.shared.Direction;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Answers {@code UNPARSED} (SPEC-033): {@code {action:"IGNORE"}} → the message is ignored (undoable), or
 * {@code {action:"MANUAL", fields:{amountPaise, direction, txnTime?, account?:{bank,last4,type?}, counterparty?,
 * channel?, refNo?}}} → your fields become a {@code MANUAL} parsed record that goes through normal matching
 * (so dedup still applies, and an email still cannot create a transaction by itself).
 */
@Component
class UnparsedResolver implements ReviewResolver {

    static final String USER_IGNORED = "USER_IGNORED";
    private static final Pattern FOUR_DIGITS = Pattern.compile("^\\d{4}$");
    private static final Pattern REF = Pattern.compile("^\\d{6,22}$");

    private final JdbcTemplate jdbc;
    private final ParsedRecords parsedRecords;
    private final ApplicationEventPublisher events;

    UnparsedResolver(JdbcTemplate jdbc, ParsedRecords parsedRecords, ApplicationEventPublisher events) {
        this.jdbc = jdbc;
        this.parsedRecords = parsedRecords;
        this.events = events;
    }

    @Override
    public ReviewType type() {
        return ReviewType.UNPARSED;
    }

    private record Manual(Bank bank, AccountType accountType, ParsedFields fields) {
    }

    @Override
    public void validate(ReviewItemView item, Map<String, Object> resolution) {
        Object action = resolution.get("action");
        if (!"IGNORE".equals(action) && !"MANUAL".equals(action)) {
            throw invalid("'action' must be IGNORE or MANUAL");
        }
        String status = rawStatus(item);
        if (!"CLASSIFIED".equals(status)) {
            throw new ApiException(HttpStatus.CONFLICT, "REVIEW_STALE", "the message is now " + status);
        }
        if ("MANUAL".equals(action)) {
            manual(item, resolution); // validates
        }
    }

    @Override
    public void apply(ReviewItemView item, Map<String, Object> resolution) {
        if ("IGNORE".equals(resolution.get("action"))) {
            jdbc.update("UPDATE raw_message SET status = 'IGNORED', ignore_reason = ? WHERE id = ?", USER_IGNORED,
                    item.rawMessageId());
            return;
        }
        Manual m = manual(item, resolution);
        UUID recordId = parsedRecords.saveManual(item.rawMessageId(), m.bank(), m.accountType(), m.fields());
        jdbc.update("UPDATE raw_message SET status = 'PARSED', ignore_reason = NULL WHERE id = ?", item.rawMessageId());
        events.publishEvent(new RecordParsed(recordId, item.rawMessageId(), RecordType.TRANSACTION)); // → matching
    }

    @Override
    public boolean canUndo(ReviewItemView item) {
        return item.resolution() != null && "IGNORE".equals(item.resolution().get("action"));
    }

    @Override
    public void undo(ReviewItemView item) {
        jdbc.update("UPDATE raw_message SET status = 'CLASSIFIED', ignore_reason = NULL WHERE id = ? AND ignore_reason = ?",
                item.rawMessageId(), USER_IGNORED);
    }

    private String rawStatus(ReviewItemView item) {
        List<String> rows = jdbc.queryForList("SELECT status FROM raw_message WHERE id = ?", String.class,
                item.rawMessageId());
        if (rows.isEmpty()) {
            throw invalid("message not found");
        }
        return rows.getFirst();
    }

    @SuppressWarnings("unchecked")
    private Manual manual(ReviewItemView item, Map<String, Object> resolution) {
        if (!(resolution.get("fields") instanceof Map<?, ?> raw)) {
            throw invalid("'fields' is required for MANUAL");
        }
        Map<String, Object> f = (Map<String, Object>) raw;

        long amount;
        if (!(f.get("amountPaise") instanceof Number n) || n.longValue() <= 0 || n.doubleValue() != n.longValue()) {
            throw invalid("fields.amountPaise must be a whole number of paise > 0");
        }
        amount = n.longValue();

        Direction direction;
        try {
            direction = Direction.valueOf(String.valueOf(f.get("direction")).toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw invalid("fields.direction must be DR or CR");
        }

        Instant txnTime;
        if (f.get("txnTime") == null) {
            txnTime = jdbc.queryForObject("SELECT received_at FROM raw_message WHERE id = ?", OffsetDateTime.class,
                    item.rawMessageId()).toInstant();
        } else {
            try {
                txnTime = OffsetDateTime.parse(String.valueOf(f.get("txnTime"))).toInstant();
            } catch (DateTimeParseException e) {
                throw invalid("fields.txnTime must be ISO-8601 with offset, e.g. 2026-11-17T21:42:00+05:30");
            }
        }

        Bank bank = null;
        AccountType accountType = null;
        String last4 = null;
        if (f.get("account") instanceof Map<?, ?> acc) {
            try {
                bank = Bank.valueOf(String.valueOf(acc.get("bank")).toUpperCase(Locale.ROOT));
                accountType = acc.get("type") == null ? AccountType.SAVINGS
                        : AccountType.valueOf(String.valueOf(acc.get("type")).toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                throw invalid("fields.account needs bank AXIS|SBI and optional type SAVINGS|CREDIT_CARD");
            }
            last4 = String.valueOf(acc.get("last4"));
            if (!FOUR_DIGITS.matcher(last4).matches()) {
                throw invalid("fields.account.last4 must be 4 digits");
            }
        }

        Channel channel = Channel.OTHER;
        if (f.get("channel") != null) {
            try {
                channel = Channel.valueOf(String.valueOf(f.get("channel")).toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                throw invalid("fields.channel is not a known channel");
            }
        }

        String refNo = f.get("refNo") == null ? null : String.valueOf(f.get("refNo"));
        if (refNo != null && !REF.matcher(refNo).matches()) {
            throw invalid("fields.refNo must be 6-22 digits");
        }
        String counterparty = f.get("counterparty") == null ? null : String.valueOf(f.get("counterparty")).strip();
        if (counterparty != null && (counterparty.isEmpty() || counterparty.length() > 200)) {
            throw invalid("fields.counterparty must be 1-200 characters");
        }
        return new Manual(bank, accountType,
                new ParsedFields(amount, direction, last4, channel, counterparty, refNo, txnTime, null));
    }

    private static ApiException invalid(String detail) {
        return new ApiException(HttpStatus.BAD_REQUEST, "INVALID_RESOLUTION", detail);
    }
}
