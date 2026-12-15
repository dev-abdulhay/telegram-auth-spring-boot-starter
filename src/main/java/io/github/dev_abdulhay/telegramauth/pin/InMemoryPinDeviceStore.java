package io.github.dev_abdulhay.telegramauth.pin;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/** Default {@link PinDeviceStore}: one instance only, lost on restart. */
public final class InMemoryPinDeviceStore implements PinDeviceStore {

    private record Key(long telegramId, String deviceHash) {}

    private final Map<Key, PinDevice> devices = new ConcurrentHashMap<>();

    @Override
    public Optional<PinDevice> find(long telegramId, String deviceHash) {
        PinDevice d = devices.get(new Key(telegramId, deviceHash));
        return d == null ? Optional.empty() : Optional.of(d.copy());
    }

    @Override
    public <T> T update(long telegramId, String deviceHash, Function<PinDevice, T> change) {
        Object[] out = new Object[1];
        devices.compute(new Key(telegramId, deviceHash), (k, current) -> {
            PinDevice working = current == null ? new PinDevice(telegramId, deviceHash) : current.copy();
            out[0] = change.apply(working);
            return working;
        });
        @SuppressWarnings("unchecked")
        T result = (T) out[0];
        return result;
    }

    @Override
    public void closeAllWindows(long telegramId) {
        devices.replaceAll((k, d) -> {
            if (k.telegramId() != telegramId) return d;
            PinDevice c = d.copy();
            c.closeWindow();
            return c;
        });
    }
}
