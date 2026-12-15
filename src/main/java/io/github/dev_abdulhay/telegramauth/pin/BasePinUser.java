package io.github.dev_abdulhay.telegramauth.pin;

import jakarta.persistence.Column;
import jakarta.persistence.Id;
import jakarta.persistence.MappedSuperclass;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Transient;
import org.springframework.data.domain.Persistable;

import java.time.OffsetDateTime;

/**
 * Stored {@link PinRecord}, one row per person. {@code @MappedSuperclass} — the host
 * subclasses it with {@code @Entity @Table(name = "...")}.
 */
@MappedSuperclass
public abstract class BasePinUser implements Persistable<Long> {

    /**
     * Set by the store for a row it is about to create, so Spring Data inserts it
     * instead of merging: a concurrent first insert must fail, not overwrite.
     */
    @Transient
    private boolean newRow;

    @Override
    public boolean isNew() { return newRow; }

    public void markNew() { this.newRow = true; }

    @PostLoad
    @PostPersist
    void markStored() { this.newRow = false; }


    @Id
    @Column(name = "telegram_id", nullable = false)
    private Long telegramId;

    @Column(name = "pin_hash", length = 255)
    private String pinHash;

    @Column(name = "pin_set_at")
    private OffsetDateTime pinSetAt;

    @Column(name = "failed_attempts", nullable = false)
    private int failedAttempts;

    @Column(name = "locked_until")
    private OffsetDateTime lockedUntil;

    @Column(name = "locked_permanently", nullable = false)
    private boolean lockedPermanently;

    @Column(name = "unlock_code_hash", length = 255)
    private String unlockCodeHash;

    @Column(name = "unlock_code_expires_at")
    private OffsetDateTime unlockCodeExpiresAt;

    @Column(name = "unlock_code_attempts", nullable = false)
    private int unlockCodeAttempts;

    @Column(name = "unlock_code_issued_by")
    private Long unlockCodeIssuedBy;

    public Long getTelegramId() { return telegramId; }
    public void setTelegramId(Long telegramId) { this.telegramId = telegramId; }
    public String getPinHash() { return pinHash; }
    public void setPinHash(String pinHash) { this.pinHash = pinHash; }
    public OffsetDateTime getPinSetAt() { return pinSetAt; }
    public void setPinSetAt(OffsetDateTime pinSetAt) { this.pinSetAt = pinSetAt; }
    public int getFailedAttempts() { return failedAttempts; }
    public void setFailedAttempts(int failedAttempts) { this.failedAttempts = failedAttempts; }
    public OffsetDateTime getLockedUntil() { return lockedUntil; }
    public void setLockedUntil(OffsetDateTime lockedUntil) { this.lockedUntil = lockedUntil; }
    public boolean isLockedPermanently() { return lockedPermanently; }
    public void setLockedPermanently(boolean lockedPermanently) { this.lockedPermanently = lockedPermanently; }
    public String getUnlockCodeHash() { return unlockCodeHash; }
    public void setUnlockCodeHash(String unlockCodeHash) { this.unlockCodeHash = unlockCodeHash; }
    public OffsetDateTime getUnlockCodeExpiresAt() { return unlockCodeExpiresAt; }
    public void setUnlockCodeExpiresAt(OffsetDateTime v) { this.unlockCodeExpiresAt = v; }
    public int getUnlockCodeAttempts() { return unlockCodeAttempts; }
    public void setUnlockCodeAttempts(int unlockCodeAttempts) { this.unlockCodeAttempts = unlockCodeAttempts; }
    public Long getUnlockCodeIssuedBy() { return unlockCodeIssuedBy; }
    public void setUnlockCodeIssuedBy(Long unlockCodeIssuedBy) { this.unlockCodeIssuedBy = unlockCodeIssuedBy; }

    @Override
    public Long getId() { return telegramId; }
}
