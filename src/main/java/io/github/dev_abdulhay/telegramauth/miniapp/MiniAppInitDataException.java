package io.github.dev_abdulhay.telegramauth.miniapp;

/**
 * Mini App data that cannot be trusted. Always answered with {@code 401} and an
 * empty body; the {@link Reason} is for logs only and the message never carries
 * the data itself.
 */
public class MiniAppInitDataException extends RuntimeException {

    public enum Reason { EMPTY, MALFORMED, BAD_HASH, EXPIRED, UNKNOWN_BOT }

    private final Reason reason;

    public MiniAppInitDataException(Reason reason) {
        super("Mini App data rejected: " + reason, null, false, false);
        this.reason = reason;
    }

    public Reason getReason() {
        return reason;
    }
}
