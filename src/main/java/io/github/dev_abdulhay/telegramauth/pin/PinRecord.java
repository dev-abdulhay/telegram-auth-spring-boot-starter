package io.github.dev_abdulhay.telegramauth.pin;

import java.time.Instant;

/**
 * One person's PIN state: the hash, the wrong-attempt counter, the lock, and at most
 * one active one-time unlock code. Mutable; stores hand out copies.
 */
public final class PinRecord {

    private final long telegramId;
    private String pinHash;
    private Instant pinSetAt;
    private int failedAttempts;
    private Instant lockedUntil;
    private boolean lockedPermanently;
    private String unlockCodeHash;
    private Instant unlockCodeExpiresAt;
    private int unlockCodeAttempts;
    private Long unlockCodeIssuedBy;

    public PinRecord(long telegramId) {
        this.telegramId = telegramId;
    }

    public PinRecord copy() {
        PinRecord c = new PinRecord(telegramId);
        c.pinHash = pinHash;
        c.pinSetAt = pinSetAt;
        c.failedAttempts = failedAttempts;
        c.lockedUntil = lockedUntil;
        c.lockedPermanently = lockedPermanently;
        c.unlockCodeHash = unlockCodeHash;
        c.unlockCodeExpiresAt = unlockCodeExpiresAt;
        c.unlockCodeAttempts = unlockCodeAttempts;
        c.unlockCodeIssuedBy = unlockCodeIssuedBy;
        return c;
    }

    /** Whether wrong PINs currently keep this person out. */
    public boolean isLocked(Instant now) {
        return lockedPermanently || (lockedUntil != null && now.isBefore(lockedUntil));
    }

    public boolean hasPin() { return pinHash != null; }

    public void clearUnlockCode() {
        unlockCodeHash = null;
        unlockCodeExpiresAt = null;
        unlockCodeAttempts = 0;
        unlockCodeIssuedBy = null;
    }

    public void clearLock() {
        failedAttempts = 0;
        lockedUntil = null;
        lockedPermanently = false;
    }

    public long getTelegramId() { return telegramId; }
    public String getPinHash() { return pinHash; }
    public void setPinHash(String pinHash) { this.pinHash = pinHash; }
    public Instant getPinSetAt() { return pinSetAt; }
    public void setPinSetAt(Instant pinSetAt) { this.pinSetAt = pinSetAt; }
    public int getFailedAttempts() { return failedAttempts; }
    public void setFailedAttempts(int failedAttempts) { this.failedAttempts = failedAttempts; }
    public Instant getLockedUntil() { return lockedUntil; }
    public void setLockedUntil(Instant lockedUntil) { this.lockedUntil = lockedUntil; }
    public boolean isLockedPermanently() { return lockedPermanently; }
    public void setLockedPermanently(boolean lockedPermanently) { this.lockedPermanently = lockedPermanently; }
    public String getUnlockCodeHash() { return unlockCodeHash; }
    public void setUnlockCodeHash(String unlockCodeHash) { this.unlockCodeHash = unlockCodeHash; }
    public Instant getUnlockCodeExpiresAt() { return unlockCodeExpiresAt; }
    public void setUnlockCodeExpiresAt(Instant unlockCodeExpiresAt) { this.unlockCodeExpiresAt = unlockCodeExpiresAt; }
    public int getUnlockCodeAttempts() { return unlockCodeAttempts; }
    public void setUnlockCodeAttempts(int unlockCodeAttempts) { this.unlockCodeAttempts = unlockCodeAttempts; }
    public Long getUnlockCodeIssuedBy() { return unlockCodeIssuedBy; }
    public void setUnlockCodeIssuedBy(Long unlockCodeIssuedBy) { this.unlockCodeIssuedBy = unlockCodeIssuedBy; }
}
