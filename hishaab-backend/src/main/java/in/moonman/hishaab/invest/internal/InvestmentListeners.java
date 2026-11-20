package in.moonman.hishaab.invest.internal;

import in.moonman.hishaab.ingest.ReprocessingCompleted;
import in.moonman.hishaab.invest.InvestmentService;
import in.moonman.hishaab.match.AccountMerged;
import in.moonman.hishaab.review.ReviewService;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
class InvestmentListeners {

    private static final Logger log = LoggerFactory.getLogger(InvestmentListeners.class);

    private final JdbcTemplate jdbc;
    private final JsonMapper json;
    private final JdbcInvestmentService investments;
    private final ReviewService review;
    private final boolean dailyRefresh;

    InvestmentListeners(JdbcTemplate jdbc, JsonMapper json, JdbcInvestmentService investments, ReviewService review,
                        @Value("${hishaab.investments.daily-refresh:true}") boolean dailyRefresh) {
        this.jdbc = jdbc;
        this.json = json;
        this.investments = investments;
        this.review = review;
        this.dailyRefresh = dailyRefresh;
    }

    /** R-030-6: an account merge moves investments too (same transaction, before the old account is deleted). */
    @EventListener
    void on(AccountMerged event) {
        jdbc.update("UPDATE investment SET account_id = ?, updated_at = now() WHERE account_id = ?",
                event.intoAccountId(), event.fromAccountId());
    }

    /**
     * R-045-8: after a full rebuild, instalments are refreshed and every status you set is re-applied by its key
     * ({@code investmentId:dueDate}); a key with no instalment any more → {@code ORPHAN_OVERRIDE}.
     */
    @EventListener
    @SuppressWarnings("unchecked")
    void on(ReprocessingCompleted event) {
        if (!event.all()) {
            return; // instalments do not depend on any single message
        }
        investments.refresh(investments.today());
        for (Map<String, Object> o : jdbc.queryForList("""
                SELECT id, instalment_key, value::text AS value FROM user_override
                WHERE field = 'INSTALMENT_STATUS' AND revoked_at IS NULL ORDER BY created_at, id""")) {
            UUID overrideId = (UUID) o.get("id");
            String key = (String) o.get("instalment_key");
            Map<String, Object> value = json.readValue((String) o.get("value"), Map.class);
            int updated = reapply(key, value);
            if (updated == 0) {
                review.openOrphan(overrideId, null, "INSTALMENT_STATUS", key, "INSTALMENT_NOT_FOUND");
            } else {
                jdbc.update("UPDATE user_override SET last_replayed_at = now() WHERE id = ?", overrideId);
            }
        }
    }

    private int reapply(String key, Map<String, Object> value) {
        int sep = key.lastIndexOf(':');
        UUID investmentId = UUID.fromString(key.substring(0, sep));
        LocalDate dueDate = LocalDate.parse(key.substring(sep + 1));
        List<Object> args = new java.util.ArrayList<>();
        StringBuilder set = new StringBuilder("updated_at = now()");
        if (value.get("status") != null) {
            set.append(", status = ?, status_source = 'USER'");
            args.add(InvestmentService.InstalmentStatus.valueOf(value.get("status").toString()).name());
        }
        if (value.get("note") != null) {
            set.append(", note = ?");
            args.add(value.get("note").toString());
        }
        args.add(investmentId);
        args.add(dueDate);
        return jdbc.update("UPDATE instalment SET " + set + " WHERE investment_id = ? AND due_date = ?", args.toArray());
    }

    /** R-045-3 / R-045-7 until SPEC-036's daily scan takes over. */
    @Scheduled(cron = "0 5 0 * * *", zone = "Asia/Kolkata")
    void daily() {
        if (dailyRefresh) {
            run("daily");
        }
    }

    @EventListener(ApplicationReadyEvent.class)
    void onStartup() {
        if (dailyRefresh) {
            run("startup");
        }
    }

    private void run(String trigger) {
        try {
            investments.refresh(investments.today());
        } catch (RuntimeException e) {
            log.error("event=investment_refresh_failed trigger={}", trigger, e);
        }
    }
}
