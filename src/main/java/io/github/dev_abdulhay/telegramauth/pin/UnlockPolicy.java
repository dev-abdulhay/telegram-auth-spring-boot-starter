package io.github.dev_abdulhay.telegramauth.pin;

/**
 * Host-side rule for who may issue a one-time unlock code to whom: roles, hierarchy,
 * monthly limits. The library never decides this; it only asks before every code.
 * Without a bean of this type every request is refused.
 */
@FunctionalInterface
public interface UnlockPolicy {

    /** Refuses everything; the default until the host declares its own policy. */
    UnlockPolicy DENY_ALL = (admin, target, history) -> false;

    /**
     * @param history the journal, e.g. to allow one unlock per person per month per level
     *                ({@link PinAuditType#UNLOCKED} and {@link PinAuditType#UNLOCK_CODE_ISSUED} entries)
     */
    boolean mayUnlock(long adminTelegramId, long targetTelegramId, PinAuditLog history);
}
