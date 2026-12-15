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
 * Stored {@link PinSession}, keyed by the sid's SHA-256. Index {@code telegram_id}
 * on the concrete table: revoking all of a person's sessions filters on it.
 * {@code @MappedSuperclass}.
 */
@MappedSuperclass
public abstract class BasePinSession implements Persistable<String> {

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
    @Column(name = "sid_hash", length = 64, nullable = false)
    private String sidHash;

    @Column(name = "telegram_id", nullable = false)
    private Long telegramId;

    @Column(name = "device_hash", length = 64)
    private String deviceHash;

    @Column(name = "created_at", nullable = false)
    private OffsetDateTime createdAt;

    @Column(name = "revoked_at")
    private OffsetDateTime revokedAt;

    public String getSidHash() { return sidHash; }
    public void setSidHash(String sidHash) { this.sidHash = sidHash; }
    public Long getTelegramId() { return telegramId; }
    public void setTelegramId(Long telegramId) { this.telegramId = telegramId; }
    public String getDeviceHash() { return deviceHash; }
    public void setDeviceHash(String deviceHash) { this.deviceHash = deviceHash; }
    public OffsetDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(OffsetDateTime createdAt) { this.createdAt = createdAt; }
    public OffsetDateTime getRevokedAt() { return revokedAt; }
    public void setRevokedAt(OffsetDateTime revokedAt) { this.revokedAt = revokedAt; }

    @Override
    public String getId() { return sidHash; }
}
