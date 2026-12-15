package io.github.dev_abdulhay.telegramauth.pin;

import jakarta.persistence.Column;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.MappedSuperclass;

import java.time.OffsetDateTime;

/**
 * Stored {@link PinAuditEntry}; the id is a random UUID, so no database sequence is
 * needed. Index {@code (target_telegram_id, at)} and {@code (actor_telegram_id, at)}
 * on the concrete table. {@code @MappedSuperclass}.
 */
@MappedSuperclass
public abstract class BasePinAuditEntry {

    @Id
    @Column(name = "id", length = 36, nullable = false)
    private String id;

    @Enumerated(EnumType.STRING)
    @Column(name = "type", length = 32, nullable = false)
    private PinAuditType type;

    @Column(name = "actor_telegram_id", nullable = false)
    private Long actorTelegramId;

    @Column(name = "target_telegram_id", nullable = false)
    private Long targetTelegramId;

    @Column(name = "at", nullable = false)
    private OffsetDateTime at;

    @Column(name = "detail", length = 255)
    private String detail;

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public PinAuditType getType() { return type; }
    public void setType(PinAuditType type) { this.type = type; }
    public Long getActorTelegramId() { return actorTelegramId; }
    public void setActorTelegramId(Long actorTelegramId) { this.actorTelegramId = actorTelegramId; }
    public Long getTargetTelegramId() { return targetTelegramId; }
    public void setTargetTelegramId(Long targetTelegramId) { this.targetTelegramId = targetTelegramId; }
    public OffsetDateTime getAt() { return at; }
    public void setAt(OffsetDateTime at) { this.at = at; }
    public String getDetail() { return detail; }
    public void setDetail(String detail) { this.detail = detail; }
}
