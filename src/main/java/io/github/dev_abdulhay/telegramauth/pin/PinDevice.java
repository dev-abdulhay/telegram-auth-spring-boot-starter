package io.github.dev_abdulhay.telegramauth.pin;

import java.time.Duration;
import java.time.Instant;

/**
 * A device as one person uses it, keyed by (telegram id, device-id hash). Holds the
 * unlock window, so a new login from a device unlocked a minute ago is not asked again
 * while a device the person never unlocked always is. Mutable; stores hand out copies.
 */
public final class PinDevice {

    private final long telegramId;
    private final String deviceHash;
    private Instant firstSeenAt;
    private Instant trustedAt;
    private Instant unlockedAt;
    private Instant lastActiveAt;

    public PinDevice(long telegramId, String deviceHash) {
        this.telegramId = telegramId;
        this.deviceHash = deviceHash;
    }

    public PinDevice copy() {
        PinDevice c = new PinDevice(telegramId, deviceHash);
        c.firstSeenAt = firstSeenAt;
        c.trustedAt = trustedAt;
        c.unlockedAt = unlockedAt;
        c.lastActiveAt = lastActiveAt;
        return c;
    }

    /** Open while both the hard maximum and the idle timeout are still ahead. */
    public boolean isUnlocked(Instant now, Duration idle, Duration max) {
        return unlockedAt != null && lastActiveAt != null
                && now.isBefore(unlockedAt.plus(max))
                && now.isBefore(lastActiveAt.plus(idle));
    }

    public void closeWindow() {
        unlockedAt = null;
    }

    public long getTelegramId() { return telegramId; }
    public String getDeviceHash() { return deviceHash; }
    public Instant getFirstSeenAt() { return firstSeenAt; }
    public void setFirstSeenAt(Instant firstSeenAt) { this.firstSeenAt = firstSeenAt; }
    /** When a correct PIN was first entered on this device; {@code null} while it is unknown. */
    public Instant getTrustedAt() { return trustedAt; }
    public void setTrustedAt(Instant trustedAt) { this.trustedAt = trustedAt; }
    public Instant getUnlockedAt() { return unlockedAt; }
    public void setUnlockedAt(Instant unlockedAt) { this.unlockedAt = unlockedAt; }
    public Instant getLastActiveAt() { return lastActiveAt; }
    public void setLastActiveAt(Instant lastActiveAt) { this.lastActiveAt = lastActiveAt; }
}
