package io.github.dev_abdulhay.telegramauth.pin;

import java.time.Instant;
import java.util.List;

/** Append-only journal of locks, unlock codes and unlocks. Newest entries first in queries. */
public interface PinAuditLog {

    void append(PinAuditEntry entry);

    /** Entries about this person since {@code since}, newest first. */
    List<PinAuditEntry> findByTarget(long targetTelegramId, Instant since);

    /** Entries made by this actor since {@code since}, newest first. */
    List<PinAuditEntry> findByActor(long actorTelegramId, Instant since);
}
