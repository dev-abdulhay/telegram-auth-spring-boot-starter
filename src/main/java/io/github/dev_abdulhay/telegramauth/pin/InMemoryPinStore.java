package io.github.dev_abdulhay.telegramauth.pin;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * Default {@link PinStore}: one instance only, and everything — locks included — is
 * lost on restart. Use the JPA store in production.
 */
public final class InMemoryPinStore implements PinStore {

    private final Map<Long, PinRecord> records = new ConcurrentHashMap<>();

    @Override
    public Optional<PinRecord> find(long telegramId) {
        PinRecord r = records.get(telegramId);
        return r == null ? Optional.empty() : Optional.of(r.copy());
    }

    @Override
    public <T> T update(long telegramId, Function<PinRecord, T> change) {
        Object[] out = new Object[1];
        records.compute(telegramId, (id, current) -> {
            PinRecord working = current == null ? new PinRecord(id) : current.copy();
            out[0] = change.apply(working);
            return working;
        });
        @SuppressWarnings("unchecked")
        T result = (T) out[0];
        return result;
    }
}
