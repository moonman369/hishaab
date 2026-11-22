package in.moonman.hishaab.auth.internal;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.context.event.EventListener;
import org.springframework.security.authentication.event.AbstractAuthenticationFailureEvent;
import org.springframework.security.authentication.event.AuthenticationSuccessEvent;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.web.authentication.WebAuthenticationDetails;
import org.springframework.stereotype.Component;

/**
 * Brute-force brake for password login: {@value #MAX_FAILURES} wrong passwords within {@link #WINDOW} for one
 * user name from one address lock that pair out for {@link #LOCK}. Per pair, so an attacker cannot lock you out
 * from your own address by guessing elsewhere. In memory (one instance).
 */
@Component
class LoginThrottle {

    static final int MAX_FAILURES = 5;
    static final Duration WINDOW = Duration.ofMinutes(15);
    static final Duration LOCK = Duration.ofMinutes(15);

    private final Clock clock;
    private final Map<String, Deque<Instant>> failures = new ConcurrentHashMap<>();
    private final Map<String, Instant> lockedUntil = new ConcurrentHashMap<>();

    LoginThrottle(Clock clock) {
        this.clock = clock;
    }

    boolean isLocked(String username, String address) {
        Instant now = clock.instant();
        return locked(key(username, address), now);
    }

    void failure(String username, String address) {
        record(key(username, address));
    }

    void success(String username, String address) {
        failures.remove(key(username, address));
        lockedUntil.remove(key(username, address));
    }

    @EventListener
    void on(AbstractAuthenticationFailureEvent event) {
        if (event.getAuthentication() instanceof UsernamePasswordAuthenticationToken token) {
            failure(String.valueOf(token.getPrincipal()), address(token.getDetails()));
        }
    }

    @EventListener
    void on(AuthenticationSuccessEvent event) {
        if (event.getAuthentication() instanceof UsernamePasswordAuthenticationToken token) {
            success(token.getName(), address(token.getDetails()));
        }
    }

    private void record(String k) {
        Instant now = clock.instant();
        Deque<Instant> times = failures.computeIfAbsent(k, x -> new ArrayDeque<>());
        synchronized (times) {
            times.addLast(now);
            while (!times.isEmpty() && times.peekFirst().isBefore(now.minus(WINDOW))) {
                times.removeFirst();
            }
            if (times.size() >= MAX_FAILURES) {
                lockedUntil.put(k, now.plus(LOCK));
                times.clear();
            }
        }
    }

    private boolean locked(String k, Instant now) {
        Instant until = lockedUntil.get(k);
        if (until == null) {
            return false;
        }
        if (!now.isBefore(until)) {
            lockedUntil.remove(k);
            return false;
        }
        return true;
    }

    private static String key(String username, String address) {
        return (username == null ? "" : username.strip().toLowerCase(java.util.Locale.ROOT)) + "|" + address;
    }

    private static String address(Object details) {
        return details instanceof WebAuthenticationDetails d && d.getRemoteAddress() != null ? d.getRemoteAddress() : "?";
    }
}
