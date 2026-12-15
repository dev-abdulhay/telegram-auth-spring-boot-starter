package io.github.dev_abdulhay.telegramauth.pin;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

/** Default {@link PinSessionStore}: one instance only, lost on restart. */
public final class InMemoryPinSessionStore implements PinSessionStore {

    private final Map<String, PinSession> sessions = new ConcurrentHashMap<>();

    @Override
    public void create(PinSession session) {
        if (sessions.putIfAbsent(session.getSidHash(), session.copy()) != null) {
            throw new IllegalStateException("duplicate sid");
        }
    }

    @Override
    public Optional<PinSession> find(String sidHash) {
        PinSession s = sessions.get(sidHash);
        return s == null ? Optional.empty() : Optional.of(s.copy());
    }

    @Override
    public <T> Optional<T> update(String sidHash, Function<PinSession, T> change) {
        Object[] out = new Object[1];
        boolean[] found = new boolean[1];
        sessions.computeIfPresent(sidHash, (k, current) -> {
            PinSession working = current.copy();
            out[0] = change.apply(working);
            found[0] = true;
            return working;
        });
        @SuppressWarnings("unchecked")
        T result = (T) out[0];
        return found[0] ? Optional.ofNullable(result) : Optional.empty();
    }

    @Override
    public int revokeAll(long telegramId, String keepSidHash, Instant at) {
        AtomicInteger n = new AtomicInteger();
        sessions.replaceAll((k, s) -> {
            if (s.getTelegramId() != telegramId || s.getRevokedAt() != null || k.equals(keepSidHash)) return s;
            PinSession c = s.copy();
            c.setRevokedAt(at);
            n.incrementAndGet();
            return c;
        });
        return n.get();
    }

    @Override
    public int purge(Instant createdBefore, Instant revokedBefore) {
        int before = sessions.size();
        sessions.values().removeIf(s -> s.getCreatedAt().isBefore(createdBefore)
                || (s.getRevokedAt() != null && s.getRevokedAt().isBefore(revokedBefore)));
        return before - sessions.size();
    }
}
