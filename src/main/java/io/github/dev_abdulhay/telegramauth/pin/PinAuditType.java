package io.github.dev_abdulhay.telegramauth.pin;

/** What a {@link PinAuditEntry} records. */
public enum PinAuditType {
    PIN_SET,
    PIN_CHANGED,
    /** Temporary lock after too many wrong PINs; the detail holds the end time. */
    LOCKED,
    /** Locked until an admin unlocks. */
    LOCKED_PERMANENTLY,
    UNLOCK_CODE_ISSUED,
    /** The person redeemed a code and set a new PIN; the actor is the admin who issued it. */
    UNLOCKED,
    SESSIONS_REVOKED
}
