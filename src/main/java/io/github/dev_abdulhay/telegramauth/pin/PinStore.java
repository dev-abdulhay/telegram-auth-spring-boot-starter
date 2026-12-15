package io.github.dev_abdulhay.telegramauth.pin;

import java.util.Optional;
import java.util.function.Function;

/**
 * Per-person PIN state. Implementations must make {@link #update} atomic per telegram
 * id: two concurrent wrong PINs must count as two, never one.
 */
public interface PinStore {

    /** A copy of the stored record, or empty when the person never set a PIN. */
    Optional<PinRecord> find(long telegramId);

    /**
     * Applies {@code change} to the person's record — a fresh one when none is stored —
     * and stores the result, all as one atomic step. {@code change} mutates the record
     * it is given and returns whatever the caller needs back.
     */
    <T> T update(long telegramId, Function<PinRecord, T> change);
}
