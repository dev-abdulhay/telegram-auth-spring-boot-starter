package io.github.dev_abdulhay.telegramauth.pin;

import java.time.Instant;

/** A refused PIN operation; {@link #getError()} says why. */
public class PinException extends RuntimeException {

    private final PinError error;
    private final Instant lockedUntil;

    public PinException(PinError error) {
        this(error, null);
    }

    /** @param lockedUntil end of a temporary lock, or {@code null} (none, or until an admin unlocks) */
    public PinException(PinError error, Instant lockedUntil) {
        super(error.code());
        this.error = error;
        this.lockedUntil = lockedUntil;
    }

    public PinError getError() { return error; }

    /** End of a temporary lock for {@link PinError#PIN_LOCKED}; {@code null} when it lasts until an admin unlocks. */
    public Instant getLockedUntil() { return lockedUntil; }
}
