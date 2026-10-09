package io.github.dev_abdulhay.telegramauth.service;

import java.util.Map;

/**
 * Event published on the {@link AuthEventBus} when a session transitions out of
 * the {@code PENDING} state. {@code AWAITING_CODE} and {@code PHONE_LINKED} are the non-terminal types;
 * {@code PHONE_LINKED} is not a session transition at all.
 */
public record AuthEvent(Type type, Map<String, Object> payload) {

    public enum Type { AWAITING_CODE, APPROVED, REJECTED, EXPIRED, PHONE_LINKED }

    /**
     * Non-terminal: the browser may now show its confirmation code. The code is
     * deliberately not carried here — it is a pure function of the token hash,
     * which every subscriber already has.
     */
    public static AuthEvent awaitingCode() {
        return new AuthEvent(Type.AWAITING_CODE, Map.of());
    }

    public static AuthEvent approved(Map<String, Object> payload) {
        return new AuthEvent(Type.APPROVED, payload);
    }

    public static AuthEvent rejected() {
        return new AuthEvent(Type.REJECTED, Map.of());
    }

    public static AuthEvent expired() {
        return new AuthEvent(Type.EXPIRED, Map.of());
    }

    /**
     * A phone number was linked to a Telegram user outside any login session
     * (Mini App layer). Published on {@code phone:<botUserId>:<telegramId>} keys,
     * never on a session's token hash.
     *
     * @param phone normalised phone, without a leading {@code +}; must not be {@code null}
     */
    public static AuthEvent phoneLinked(String phone) {
        return new AuthEvent(Type.PHONE_LINKED, Map.of("phone", phone));
    }
}
