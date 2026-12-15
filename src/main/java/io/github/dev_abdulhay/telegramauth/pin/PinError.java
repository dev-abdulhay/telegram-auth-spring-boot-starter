package io.github.dev_abdulhay.telegramauth.pin;

/**
 * Why a PIN operation was refused. {@link #code()} is the stable string sent to
 * clients; {@link #httpStatus()} is what {@link AbstractPinController} answers with.
 */
public enum PinError {

    /** The sid is unknown, revoked, expired, or was bound to another device. */
    SESSION_INVALID("session_invalid", 401),
    /** The user has no PIN yet. */
    PIN_NOT_SET("pin_not_set", 409),
    /** {@code setPin} without the old PIN while one is set. */
    PIN_ALREADY_SET("pin_already_set", 409),
    /** Wrong length, not digits only, or too easy to guess. */
    PIN_WEAK("pin_weak", 400),
    PIN_WRONG("pin_wrong", 401),
    /** Too many wrong PINs; temporary or until an admin unlocks it. */
    PIN_LOCKED("pin_locked", 423),
    /** The unlock window is closed; the client must ask for the PIN. */
    PIN_REQUIRED("pin_required", 403),
    /** The host's {@link UnlockPolicy} said no. */
    UNLOCK_NOT_ALLOWED("unlock_not_allowed", 403),
    /** No active code, wrong code, expired, used, or out of attempts. */
    UNLOCK_CODE_INVALID("unlock_code_invalid", 401);

    private final String code;
    private final int httpStatus;

    PinError(String code, int httpStatus) {
        this.code = code;
        this.httpStatus = httpStatus;
    }

    public String code() { return code; }

    public int httpStatus() { return httpStatus; }
}
