package com.guest.auth;

import com.guest.common.ApiException;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * Limits password guessing per username and per IP address. An attempt is counted before the password
 * is checked, so parallel requests cannot get past the limit. Unknown usernames are treated like real
 * ones. Counts are kept in memory (single server instance) and reset on restart.
 */
@Component
public class LoginThrottle {
    private record Window(int attempts, Instant resetsAt) {}

    private final LoginProperties properties;
    private final Map<String, Window> windows = new HashMap<>();

    public LoginThrottle(LoginProperties properties) {
        this.properties = properties;
    }

    public synchronized void begin(String username, String ip) {
        Instant now = Instant.now();
        if (windows.size() > 10_000) windows.values().removeIf(w -> !w.resetsAt().isAfter(now));
        check(userKey(username), properties.maxFailuresPerUser(), now);
        check(ipKey(ip), properties.maxFailuresPerIp(), now);
        count(userKey(username), now);
        count(ipKey(ip), now);
    }

    /** Clears the username's count and gives the IP address back this one attempt. */
    public synchronized void succeeded(String username, String ip) {
        windows.remove(userKey(username));
        windows.computeIfPresent(ipKey(ip), (k, w) -> new Window(w.attempts() - 1, w.resetsAt()));
    }

    public synchronized void clear() {
        windows.clear();
    }

    private void check(String key, int limit, Instant now) {
        Window w = windows.get(key);
        if (w != null && w.resetsAt().isAfter(now) && w.attempts() >= limit) {
            long seconds = Math.max(1, Duration.between(now, w.resetsAt()).toSeconds());
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "TOO_MANY_ATTEMPTS",
                    "Too many failed attempts. Try again later", seconds);
        }
    }

    private void count(String key, Instant now) {
        Window w = windows.get(key);
        int attempts = w != null && w.resetsAt().isAfter(now) ? w.attempts() : 0;
        windows.put(key, new Window(attempts + 1, now.plus(properties.lockDuration())));
    }

    private static String userKey(String username) { return "user:" + username.toLowerCase(Locale.ROOT); }
    private static String ipKey(String ip) { return "ip:" + ip; }
}
