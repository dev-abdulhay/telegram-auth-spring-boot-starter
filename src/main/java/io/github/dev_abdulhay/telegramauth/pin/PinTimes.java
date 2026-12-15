package io.github.dev_abdulhay.telegramauth.pin;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

/** Instant ↔ OffsetDateTime (UTC) for the JPA stores. */
final class PinTimes {

    private PinTimes() {
    }

    static OffsetDateTime toDb(Instant i) {
        return i == null ? null : i.atOffset(ZoneOffset.UTC);
    }

    static Instant fromDb(OffsetDateTime t) {
        return t == null ? null : t.toInstant();
    }
}
