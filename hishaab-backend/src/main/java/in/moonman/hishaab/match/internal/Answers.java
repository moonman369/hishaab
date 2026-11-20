package in.moonman.hishaab.match.internal;

import in.moonman.hishaab.shared.ApiException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;

/** Reading review payloads and answers safely; every problem is a 400 {@code INVALID_RESOLUTION} (R-033-2). */
final class Answers {

    private Answers() {
    }

    static String action(Map<String, Object> resolution, String... allowed) {
        Object action = resolution.get("action");
        if (!(action instanceof String s) || !Arrays.asList(allowed).contains(s)) {
            throw invalid("'action' must be one of " + Arrays.toString(allowed));
        }
        return s;
    }

    static UUID uuid(Map<String, Object> map, String key) {
        UUID id = optionalUuid(map, key);
        if (id == null) {
            throw invalid("'" + key + "' is required");
        }
        return id;
    }

    static UUID optionalUuid(Map<String, Object> map, String key) {
        Object v = map == null ? null : map.get(key);
        if (v == null) {
            return null;
        }
        try {
            return UUID.fromString(v.toString());
        } catch (IllegalArgumentException e) {
            throw invalid("'" + key + "' must be a UUID");
        }
    }

    static List<String> stringList(Map<String, Object> map, String key) {
        Object v = map.get(key);
        if (!(v instanceof List<?> list)) {
            return List.of();
        }
        return list.stream().map(String::valueOf).toList();
    }

    static ApiException invalid(String detail) {
        return new ApiException(HttpStatus.BAD_REQUEST, "INVALID_RESOLUTION", detail);
    }
}
