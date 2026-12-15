package io.github.dev_abdulhay.telegramauth.pin;

import java.time.Instant;
import java.util.Optional;
import java.util.function.Function;

/** Sessions the library issued, keyed by the sid's hash; {@link #update} is atomic per session. */
public interface PinSessionStore {

    void create(PinSession session);

    Optional<PinSession> find(String sidHash);

    /**
     * Applies {@code change} to the stored session and saves it atomically.
     *
     * @return the change's result, or empty when no such session exists
     */
    <T> Optional<T> update(String sidHash, Function<PinSession, T> change);

    /**
     * Revokes every live session of this person except {@code keepSidHash} (may be {@code null}).
     *
     * @return how many were revoked
     */
    int revokeAll(long telegramId, String keepSidHash, Instant at);

    /** Deletes sessions created before {@code createdBefore} or revoked before {@code revokedBefore}. */
    int purge(Instant createdBefore, Instant revokedBefore);
}
