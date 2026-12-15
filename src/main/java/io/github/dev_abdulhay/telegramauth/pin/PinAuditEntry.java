package io.github.dev_abdulhay.telegramauth.pin;

import java.time.Instant;

/**
 * One journal line: who did what to whom, and when.
 *
 * @param actorTelegramId who acted; equals the target for the person's own actions
 * @param detail          free text, may be {@code null}
 */
public record PinAuditEntry(PinAuditType type, long actorTelegramId, long targetTelegramId,
                            Instant at, String detail) {
}
