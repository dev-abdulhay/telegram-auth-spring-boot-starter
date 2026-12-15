package io.github.dev_abdulhay.telegramauth.pin;

/** Result of {@link PinService#check}. */
public enum PinStatus {
    /** The unlock window is open; let the request through. */
    UNLOCKED,
    /** Ask for the PIN, then call {@link PinService#unlock}. */
    PIN_REQUIRED,
    /** The person has no PIN yet; ask them to set one. */
    PIN_NOT_SET,
    /** Too many wrong PINs; see {@link PinCheck#lockedUntil()}. */
    LOCKED,
    /** Unknown, revoked or expired sid, or one bound to another device. Log in again. */
    SESSION_INVALID
}
