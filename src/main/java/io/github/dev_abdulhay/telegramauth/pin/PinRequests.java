package io.github.dev_abdulhay.telegramauth.pin;

/** Request bodies for {@link AbstractPinController}. */
public final class PinRequests {

    private PinRequests() {
    }

    /** {@code oldPin} is {@code null} for the first PIN. */
    public record SetPin(String oldPin, String newPin) {}

    public record Unlock(String pin) {}

    public record Redeem(String code, String newPin) {}

    /** {@code pin} is the admin's own PIN, asked again because issuing a code is critical. */
    public record IssueCode(String pin, long targetTelegramId) {}
}
