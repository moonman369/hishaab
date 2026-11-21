package in.moonman.hishaab.invest.internal;

import in.moonman.hishaab.ingest.RawMessages;
import in.moonman.hishaab.invest.internal.InstalmentMatcher.Candidate;
import in.moonman.hishaab.invest.internal.InstalmentMatcher.Evidence;
import in.moonman.hishaab.invest.internal.InstalmentMatcher.EvidenceKind;
import in.moonman.hishaab.invest.internal.InstalmentMatcher.Rules;
import in.moonman.hishaab.match.TransactionOps;
import in.moonman.hishaab.match.TransactionOps.TxnInfo;
import in.moonman.hishaab.parse.ParsedMessage.RecordType;
import in.moonman.hishaab.parse.ParsedRecords;
import in.moonman.hishaab.parse.ParsedRecords.StoredRecord;
import in.moonman.hishaab.review.ReviewService;
import in.moonman.hishaab.review.ReviewService.OpenReview;
import in.moonman.hishaab.review.ReviewService.ReviewType;
import in.moonman.hishaab.settings.SettingsService;
import in.moonman.hishaab.shared.Direction;
import in.moonman.hishaab.shared.Ids;
import in.moonman.hishaab.shared.TimeConfig;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * SPEC-046: turns bank debits, fund-house allotments and failed debits into instalment evidence and automatic
 * statuses. Runs inside the caller's transaction (processing or review answer). Never logs message text (H-6).
 */
@Component
class InstalmentMatching {

    private static final Logger log = LoggerFactory.getLogger(InstalmentMatching.class);

    /**
     * Where evidence comes from. {@code rawMessageId}: the message itself (fund-house, failed) or the transaction's
     * anchor message — the stable identity used for review keys across rebuilds.
     */
    record Source(EvidenceKind kind, UUID transactionId, UUID parsedRecordId, String rawMessageId, Evidence evidence,
                  String counterparty) {
    }

    private final JdbcTemplate jdbc;
    private final JsonMapper json;
    private final TransactionOps txns;
    private final ParsedRecords records;
    private final RawMessages raws;
    private final ReviewService review;
    private final SettingsService settings;
    private final JdbcInvestmentService investments;

    InstalmentMatching(JdbcTemplate jdbc, JsonMapper json, TransactionOps txns, ParsedRecords records,
                       RawMessages raws, ReviewService review, SettingsService settings,
                       JdbcInvestmentService investments) {
        this.jdbc = jdbc;
        this.json = json;
        this.txns = txns;
        this.records = records;
        this.raws = raws;
        this.review = review;
        this.settings = settings;
        this.investments = investments;
    }

    // ---- sources (R-046-1) --------------------------------------------------------------------------------

    /** A visible debit still SPEND or INVESTMENT; a kind you chose other than INVESTMENT wins (R-046-6). */
    Optional<Source> forTransaction(UUID txnId) {
        Optional<TxnInfo> loaded = txns.find(txnId);
        if (loaded.isEmpty()) {
            return Optional.empty();
        }
        TxnInfo t = loaded.get();
        boolean eligible = t.direction() == Direction.DR && !"HIDDEN".equals(t.status())
                && ("INVESTMENT".equals(t.kind()) || "SPEND".equals(t.kind()) && "AUTO".equals(t.kindSource()));
        if (!eligible || t.anchorRawMessageId() == null) {
            return Optional.empty();
        }
        Evidence e = new Evidence(EvidenceKind.BANK_DEBIT, t.amountPaise(), date(t.txnTime()), t.accountId(),
                txns.text(txnId));
        return Optional.of(new Source(EvidenceKind.BANK_DEBIT, txnId, null, t.anchorRawMessageId(), e, t.counterparty()));
    }

    Optional<Source> forAllotment(UUID parsedRecordId) {
        return records.find(parsedRecordId)
                .filter(r -> r.recordType() == RecordType.INVESTMENT_CONFIRMATION)
                .map(r -> {
                    String text = raws.find(r.rawMessageId()).map(RawMessages.RawView::body).orElse("");
                    Evidence e = new Evidence(EvidenceKind.AMC_CONFIRMATION, r.fields().amountPaise(),
                            date(r.fields().txnTime()), null, text);
                    return new Source(EvidenceKind.AMC_CONFIRMATION, null, r.id(), r.rawMessageId(), e, null);
                });
    }

    /** Only failed debits that read like an investment and name exactly one amount (never guess, H-9). */
    Optional<Source> forFailed(String rawMessageId) {
        return raws.find(rawMessageId)
                .filter(r -> InstalmentMatcher.looksLikeInvestment(r.body(), settings.investmentsSipHints()))
                .flatMap(r -> InstalmentMatcher.singleAmount(r.body()).map(amount -> new Source(
                        EvidenceKind.FAILED_DEBIT, null, null, r.id(),
                        new Evidence(EvidenceKind.FAILED_DEBIT, amount, date(r.receivedAt()), null, r.body()), null)));
    }

    /** Rebuilds the source a review item is about (fresh ids after a replay). */
    Optional<Source> fromPayload(Map<String, Object> payload) {
        Object kind = payload.get("source");
        if (kind == null) {
            return Optional.empty();
        }
        return switch (EvidenceKind.valueOf(kind.toString())) {
            case BANK_DEBIT -> Optional.ofNullable(payload.get("transactionId"))
                    .flatMap(id -> forTransaction(UUID.fromString(id.toString())));
            case AMC_CONFIRMATION -> Optional.ofNullable(payload.get("parsedRecordId"))
                    .flatMap(id -> forAllotment(UUID.fromString(id.toString())));
            case FAILED_DEBIT -> Optional.ofNullable(payload.get("rawMessageId")).flatMap(id -> forFailed(id.toString()));
        };
    }

    // ---- matching (R-046-2..8) ----------------------------------------------------------------------------

    /**
     * @param resolvingItemId the review item being answered right now (not counted as an open question), or null
     */
    void run(Source s, UUID resolvingItemId) {
        if (hasEvidence(s)) {
            return; // already proves an instalment (one per transaction / message)
        }
        List<Candidate> matches = InstalmentMatcher.candidates(s.evidence(), pool(s.evidence().date()), rules());
        if (matches.size() == 1) {
            attach(s, matches.getFirst().instalmentId(), resolvingItemId);
        } else if (matches.size() > 1) {
            askWhich(s, matches);
        } else if (s.kind() == EvidenceKind.AMC_CONFIRMATION
                || s.kind() == EvidenceKind.BANK_DEBIT && !"INVESTMENT".equals(kindOf(s))
                   && InstalmentMatcher.looksLikeInvestment(s.evidence().text(), settings.investmentsSipHints())) {
            suggest(s);
        }
        // 0 candidates for a failed debit, or an ordinary debit: nothing (R-046-8).
    }

    /** Instalments of active investments whose window could contain {@code date}, with their evidence kinds. */
    List<Candidate> pool(LocalDate date) {
        Rules r = rules();
        return jdbc.query("""
                        SELECT i.id, i.investment_id, v.name, i.due_date, i.expected_paise, v.account_id,
                               v.match_text::text AS match_text,
                               ARRAY(SELECT e.kind FROM instalment_evidence e WHERE e.instalment_id = i.id) AS kinds
                        FROM instalment i JOIN investment v ON v.id = i.investment_id
                        WHERE v.active AND i.due_date BETWEEN ? AND ?
                        ORDER BY i.due_date, v.name, i.id""",
                this::candidate, date.minusDays(r.daysAfter()), date.plusDays(r.daysBefore()));
    }

    /**
     * R-046-6/9/10: evidence row; automatic status recomputed (a status you set is kept); a bank debit becomes an
     * INVESTMENT and its question-hold is lifted.
     */
    void attach(Source s, UUID instalmentId, UUID resolvingItemId) {
        int added = jdbc.update("""
                        INSERT INTO instalment_evidence (id, instalment_id, kind, transaction_id, parsed_record_id,
                                                         raw_message_id)
                        VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT DO NOTHING""",
                Ids.newId(), instalmentId, s.kind().name(), s.transactionId(), s.parsedRecordId(),
                s.transactionId() == null ? s.rawMessageId() : null);
        if (added == 0) {
            return;
        }
        investments.recomputeAuto(List.of(instalmentId), investments.today());
        if (s.transactionId() != null) {
            txns.markInvestment(s.transactionId());
        }
        if (resolvingItemId == null) { // later data settled earlier questions about this source
            review.autoClose(ambiguousKey(s.rawMessageId()));
            review.autoClose(suggestionKey(s.rawMessageId()));
        }
        if (s.transactionId() != null) {
            txns.confirmIfSettled(s.transactionId(), resolvingItemId);
        }
        log.info("event=instalment_evidence kind={} instalmentId={}", s.kind(), instalmentId);
    }

    private void askWhich(Source s, List<Candidate> matches) {
        Map<String, Object> payload = basePayload(s);
        payload.put("candidates", matches.stream().map(c -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("instalmentId", c.instalmentId().toString());
            m.put("investmentId", c.investmentId().toString());
            m.put("investmentName", c.investmentName());
            m.put("dueDate", c.dueDate().toString());
            m.put("expectedPaise", c.expectedPaise());
            return m;
        }).toList());
        hold(s);
        review.open(new OpenReview(ReviewType.INSTALMENT_AMBIGUOUS, ambiguousKey(s.rawMessageId()), payload,
                s.rawMessageId(), s.transactionId()));
    }

    /** R-046-7/8: "Create SIP schedule from this?" with a suggested monthly schedule. */
    private void suggest(Source s) {
        Map<String, Object> payload = basePayload(s);
        LocalDate d = s.evidence().date();
        long amount = s.kind() == EvidenceKind.AMC_CONFIRMATION
                ? (s.evidence().amountPaise() + 99) / 100 * 100 // allotments are short by stamp duty
                : s.evidence().amountPaise();
        Map<String, Object> suggestion = new LinkedHashMap<>();
        suggestion.put("name", s.counterparty() != null ? s.counterparty() : "SIP");
        suggestion.put("type", "SIP");
        suggestion.put("amountPaise", amount);
        suggestion.put("accountId", s.evidence().accountId() == null ? null : s.evidence().accountId().toString());
        suggestion.put("frequency", "MONTHLY");
        suggestion.put("scheduleDay", d.getDayOfMonth());
        suggestion.put("startDate", d.toString());
        payload.put("suggestion", suggestion);
        hold(s);
        review.open(new OpenReview(ReviewType.SIP_SCHEDULE_SUGGESTION, suggestionKey(s.rawMessageId()), payload,
                s.rawMessageId(), s.transactionId()));
    }

    /** A bank debit stays out of totals until you answer (R-046-6/7). */
    private void hold(Source s) {
        if (s.transactionId() != null) {
            txns.setPending(s.transactionId());
        }
    }

    private Map<String, Object> basePayload(Source s) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("source", s.kind().name());
        if (s.transactionId() != null) {
            payload.put("transactionId", s.transactionId().toString());
        }
        if (s.parsedRecordId() != null) {
            payload.put("parsedRecordId", s.parsedRecordId().toString());
        }
        payload.put("rawMessageId", s.rawMessageId());
        payload.put("amountPaise", s.evidence().amountPaise());
        payload.put("date", s.evidence().date().toString());
        return payload;
    }

    /** For LINK answers: the investment's instalment in this source's window, nearest due date first. */
    Optional<UUID> instalmentInWindow(UUID investmentId, Source s) {
        LocalDate d = s.evidence().date();
        return pool(d).stream()
                .filter(c -> c.investmentId().equals(investmentId))
                .filter(c -> InstalmentMatcher.inWindow(d, c.dueDate(), rules()))
                .min(Comparator.comparingLong(c -> Math.abs(c.dueDate().toEpochDay() - d.toEpochDay())))
                .map(Candidate::instalmentId);
    }

    // ---- reprocessing (R-046-11) --------------------------------------------------------------------------

    /** Before a rebuild: evidence is derived; automatic statuses go back to SCHEDULED and re-form. */
    void clearAll() {
        jdbc.update("DELETE FROM instalment_evidence");
        jdbc.update("""
                UPDATE instalment SET status = 'SCHEDULED', updated_at = now()
                WHERE status_source = 'AUTO' AND status IN ('CONFIRMED', 'FAILED')""");
    }

    /** Before one message is reprocessed: its own evidence goes (transactions and records cascade). */
    void clearFor(String rawMessageId) {
        jdbc.update("DELETE FROM instalment_evidence WHERE raw_message_id = ?", rawMessageId);
    }

    /** After reprocessing: automatic CONFIRMED/FAILED statuses that lost all their evidence are recomputed. */
    int recomputeOrphaned() {
        List<UUID> ids = jdbc.queryForList("""
                SELECT i.id FROM instalment i
                WHERE i.status_source = 'AUTO' AND i.status IN ('CONFIRMED', 'FAILED')
                  AND NOT EXISTS (SELECT 1 FROM instalment_evidence e WHERE e.instalment_id = i.id)""", UUID.class);
        return investments.recomputeAuto(ids, investments.today());
    }

    // ---- helpers ------------------------------------------------------------------------------------------

    static String ambiguousKey(String rawMessageId) {
        return ReviewType.INSTALMENT_AMBIGUOUS + ":" + rawMessageId;
    }

    static String suggestionKey(String rawMessageId) {
        return ReviewType.SIP_SCHEDULE_SUGGESTION + ":" + rawMessageId;
    }

    private boolean hasEvidence(Source s) {
        return Boolean.TRUE.equals(s.transactionId() != null
                ? jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM instalment_evidence WHERE transaction_id = ?)",
                        Boolean.class, s.transactionId())
                : jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM instalment_evidence WHERE raw_message_id = ? "
                        + "OR parsed_record_id = ?)", Boolean.class, s.rawMessageId(), s.parsedRecordId()));
    }

    private String kindOf(Source s) {
        return s.transactionId() == null ? null : txns.find(s.transactionId()).map(TxnInfo::kind).orElse(null);
    }

    Rules rules() {
        return new Rules(settings.investmentsWindowDaysBefore(), settings.investmentsWindowDaysAfter(),
                settings.investmentsAmcTolerancePpm());
    }

    private static LocalDate date(Instant i) {
        return LocalDate.ofInstant(i, TimeConfig.IST);
    }

    @SuppressWarnings("unchecked")
    private Candidate candidate(ResultSet rs, int n) throws SQLException {
        Set<EvidenceKind> kinds = EnumSet.noneOf(EvidenceKind.class);
        Array array = rs.getArray("kinds");
        if (array != null) {
            for (Object k : (Object[]) array.getArray()) {
                kinds.add(EvidenceKind.valueOf(k.toString()));
            }
        }
        return new Candidate(rs.getObject("id", UUID.class), rs.getObject("investment_id", UUID.class),
                rs.getString("name"), rs.getObject("due_date", LocalDate.class), rs.getLong("expected_paise"),
                rs.getObject("account_id", UUID.class), json.readValue(rs.getString("match_text"), List.class), kinds);
    }
}
