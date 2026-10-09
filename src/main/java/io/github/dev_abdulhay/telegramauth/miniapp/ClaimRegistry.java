package io.github.dev_abdulhay.telegramauth.miniapp;

import java.time.Instant;
import java.util.Comparator;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Open Mini App claims, keyed by token hash: who claimed the session and how many
 * wrong codes they have spent. JVM-local like {@code DefaultAuthFlow}'s pending
 * logins; an entry dies with its session ({@code expiresAt}), and losing one (a
 * restart) just makes the next confirm answer {@code 410}.
 */
final class ClaimRegistry {

    private static final int MAX_ENTRIES = 10_000;

    record Claim(long telegramId, int used, Instant expiresAt) { }

    private final ConcurrentHashMap<String, Claim> claims = new ConcurrentHashMap<>();

    void open(String tokenHash, long telegramId, Instant expiresAt) {
        purge();
        if (claims.size() >= MAX_ENTRIES && !claims.containsKey(tokenHash)) {
            claims.entrySet().stream()
                    .min(Comparator.comparing(e -> e.getValue().expiresAt()))
                    .ifPresent(oldest -> claims.remove(oldest.getKey(), oldest.getValue()));
        }
        claims.put(tokenHash, new Claim(telegramId, 0, expiresAt));
    }

    /** @return the live claim, or {@code null} when absent or past its session's expiry */
    Claim get(String tokenHash) {
        Claim c = claims.get(tokenHash);
        if (c == null) return null;
        if (c.expiresAt().isBefore(Instant.now())) {
            claims.remove(tokenHash, c);
            return null;
        }
        return c;
    }

    /**
     * Atomically spends one attempt for {@code telegramId}'s claim.
     *
     * @return attempts used including this one; {@code -1} when there is no live claim,
     *         it belongs to another account, or its attempts are already spent
     */
    int reserveAttempt(String tokenHash, long telegramId, int max) {
        int[] result = {-1};
        claims.computeIfPresent(tokenHash, (k, c) -> {
            if (c.telegramId() != telegramId || c.used() >= max || c.expiresAt().isBefore(Instant.now())) {
                return c;
            }
            result[0] = c.used() + 1;
            return new Claim(c.telegramId(), c.used() + 1, c.expiresAt());
        });
        return result[0];
    }

    void close(String tokenHash) {
        claims.remove(tokenHash);
    }

    private void purge() {
        Instant now = Instant.now();
        claims.values().removeIf(c -> c.expiresAt().isBefore(now));
    }
}
