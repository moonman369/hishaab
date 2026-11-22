package in.moonman.hishaab.query.web;

import io.swagger.v3.oas.annotations.Operation;
import in.moonman.hishaab.query.TransactionQuery;
import in.moonman.hishaab.query.TransactionQuery.Detail;
import in.moonman.hishaab.query.TransactionQuery.Filter;
import in.moonman.hishaab.query.TransactionQuery.Page;
import in.moonman.hishaab.query.TransactionQuery.Sort;
import in.moonman.hishaab.query.TransactionQuery.SourceFilter;
import in.moonman.hishaab.shared.ApiException;
import in.moonman.hishaab.shared.Channel;
import in.moonman.hishaab.shared.Direction;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * SPEC-040 {@code GET /api/v1/transactions}. Multi-valued filters accept repeated params or commas
 * ({@code kind=SPEND&kind=INCOME} or {@code kind=SPEND,INCOME}). Every bad value → 400 {@code VALIDATION_FAILED}.
 */
@RestController
@RequestMapping("/api/v1/transactions")
class TransactionController {

    private final TransactionQuery query;

    TransactionController(TransactionQuery query) {
        this.query = query;
    }

    @Operation(operationId = "listTransactions")
    @GetMapping
    Page list(@RequestParam(required = false) String from, @RequestParam(required = false) String to,
              @RequestParam(required = false) String direction,
              @RequestParam(required = false) List<String> kind,
              @RequestParam(required = false) List<String> accountId,
              @RequestParam(required = false) List<String> categoryId,
              @RequestParam(required = false) List<String> merchantId,
              @RequestParam(required = false) Long minPaise, @RequestParam(required = false) Long maxPaise,
              @RequestParam(required = false) List<String> channel,
              @RequestParam(required = false) String source,
              @RequestParam(required = false) List<String> status,
              @RequestParam(required = false) List<String> categorySource,
              @RequestParam(required = false) String q,
              @RequestParam(defaultValue = "time_desc") String sort,
              @RequestParam(defaultValue = "50") int limit,
              @RequestParam(required = false) String cursor) {
        Filter filter = filter(from, to, direction, kind, accountId, categoryId, merchantId, minPaise, maxPaise,
                channel, source, status, categorySource, q);
        return query.list(filter, parse("sort", sort, v -> Sort.valueOf(v.toUpperCase(Locale.ROOT))), limit, cursor);
    }

    /** The SPEC-040 filter from request parameters (shared with the summary, SPEC-041). */
    static Filter filter(String from, String to, String direction, List<String> kind, List<String> accountId,
                         List<String> categoryId, List<String> merchantId, Long minPaise, Long maxPaise,
                         List<String> channel, String source, List<String> status, List<String> categorySource,
                         String q) {
        return new Filter(date("from", from), date("to", to),
                direction == null ? null : parse("direction", direction, Direction::valueOf),
                upper(kind), set("accountId", accountId, UUID::fromString), set("categoryId", categoryId, UUID::fromString),
                set("merchantId", merchantId, UUID::fromString), minPaise, maxPaise,
                set("channel", channel, v -> Channel.valueOf(v.toUpperCase(Locale.ROOT))),
                source == null ? null : parse("source", source, v -> SourceFilter.valueOf(v.toUpperCase(Locale.ROOT))),
                upper(status), upper(categorySource), q);
    }

    @Operation(operationId = "getTransaction")
    @GetMapping("/{id}")
    Detail get(@PathVariable UUID id) {
        return query.get(id);
    }

    private static LocalDate date(String name, String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(value);
        } catch (DateTimeParseException e) {
            throw invalid("'" + name + "' must be an ISO date (yyyy-MM-dd)");
        }
    }

    private static Set<String> upper(List<String> values) {
        return set("value", values, v -> v.toUpperCase(Locale.ROOT));
    }

    /** Repeated params and comma-separated lists both work; blanks are ignored. */
    private static <T> Set<T> set(String name, List<String> values, Function<String, T> parser) {
        Set<T> result = new LinkedHashSet<>();
        if (values != null) {
            for (String value : values) {
                for (String part : value.split(",")) {
                    if (!part.isBlank()) {
                        result.add(parse(name, part.strip(), parser));
                    }
                }
            }
        }
        return result;
    }

    static <T> T parse(String name, String value, Function<String, T> parser) {
        try {
            return parser.apply(value);
        } catch (IllegalArgumentException e) {
            throw invalid("'" + name + "' has an invalid value: " + value);
        }
    }

    private static ApiException invalid(String detail) {
        return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", detail);
    }
}
