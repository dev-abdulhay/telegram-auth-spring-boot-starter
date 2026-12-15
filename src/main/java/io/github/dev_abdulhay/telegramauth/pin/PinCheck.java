package io.github.dev_abdulhay.telegramauth.pin;

import java.time.Instant;

/**
 * @param telegramId  the session's owner; {@code null} for {@link PinStatus#SESSION_INVALID}
 * @param knownDevice whether a correct PIN was ever entered on this device by this person
 * @param lockedUntil end of a temporary lock; {@code null} when not locked or locked until an admin unlocks
 */
public record PinCheck(PinStatus status, Long telegramId, boolean knownDevice, Instant lockedUntil) {

    static PinCheck invalid() {
        return new PinCheck(PinStatus.SESSION_INVALID, null, false, null);
    }

    public boolean isUnlocked() {
        return status == PinStatus.UNLOCKED;
    }
}
