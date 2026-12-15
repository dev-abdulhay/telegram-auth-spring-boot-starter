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
 * Stored {@link PinDevice}. The key is {@code "<telegramId>:<deviceHash>"}, so one
 * person-device pair is one row without a composite key. {@code @MappedSuperclass}.
 */
@MappedSuperclass
public abstract class BasePinDevice implements Persistable<String> {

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
    @Column(name = "id", length = 96, nullable = false)
    private String id;

    @Column(name = "telegram_id", nullable = false)
    private Long telegramId;

    @Column(name = "device_hash", length = 64, nullable = false)
    private String deviceHash;

    @Column(name = "first_seen_at")
    private OffsetDateTime firstSeenAt;

    @Column(name = "trusted_at")
    private OffsetDateTime trustedAt;

    @Column(name = "unlocked_at")
    private OffsetDateTime unlockedAt;

    @Column(name = "last_active_at")
    private OffsetDateTime lastActiveAt;

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public Long getTelegramId() { return telegramId; }
    public void setTelegramId(Long telegramId) { this.telegramId = telegramId; }
    public String getDeviceHash() { return deviceHash; }
    public void setDeviceHash(String deviceHash) { this.deviceHash = deviceHash; }
    public OffsetDateTime getFirstSeenAt() { return firstSeenAt; }
    public void setFirstSeenAt(OffsetDateTime firstSeenAt) { this.firstSeenAt = firstSeenAt; }
    public OffsetDateTime getTrustedAt() { return trustedAt; }
    public void setTrustedAt(OffsetDateTime trustedAt) { this.trustedAt = trustedAt; }
    public OffsetDateTime getUnlockedAt() { return unlockedAt; }
    public void setUnlockedAt(OffsetDateTime unlockedAt) { this.unlockedAt = unlockedAt; }
    public OffsetDateTime getLastActiveAt() { return lastActiveAt; }
    public void setLastActiveAt(OffsetDateTime lastActiveAt) { this.lastActiveAt = lastActiveAt; }
}
