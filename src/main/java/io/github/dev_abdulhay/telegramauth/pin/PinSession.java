package io.github.dev_abdulhay.telegramauth.pin;

import java.time.Duration;
import java.time.Instant;

/**
 * A login session the library issued a sid for. Only the sid's hash is stored. The
 * device is bound on the first check that names one; after that another device
 * presenting the same sid is refused. Mutable; stores hand out copies.
 */
public final class PinSession {

    private final String sidHash;
    private final long telegramId;
    private final Instant createdAt;
    private String deviceHash;
    private Instant revokedAt;

    public PinSession(String sidHash, long telegramId, Instant createdAt) {
        this.sidHash = sidHash;
        this.telegramId = telegramId;
        this.createdAt = createdAt;
    }

    public PinSession copy() {
        PinSession c = new PinSession(sidHash, telegramId, createdAt);
        c.deviceHash = deviceHash;
        c.revokedAt = revokedAt;
        return c;
    }

    public boolean isLive(Instant now, Duration ttl) {
        return revokedAt == null && now.isBefore(createdAt.plus(ttl));
    }

    public String getSidHash() { return sidHash; }
    public long getTelegramId() { return telegramId; }
    public Instant getCreatedAt() { return createdAt; }
    public String getDeviceHash() { return deviceHash; }
    public void setDeviceHash(String deviceHash) { this.deviceHash = deviceHash; }
    public Instant getRevokedAt() { return revokedAt; }
    public void setRevokedAt(Instant revokedAt) { this.revokedAt = revokedAt; }
}
