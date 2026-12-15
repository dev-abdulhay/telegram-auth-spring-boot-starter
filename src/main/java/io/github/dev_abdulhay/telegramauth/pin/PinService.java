package io.github.dev_abdulhay.telegramauth.pin;

import io.github.dev_abdulhay.telegramauth.security.TokenGenerator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * The PIN layer: sessions with an unlock window, PIN entry with growing locks, and
 * admin-issued one-time unlock codes.
 *
 * <p>Typical use: the host's approve handler calls {@link #openSession} and puts the
 * returned sid into its own token; every protected request calls {@link #check}
 * (or lets {@link PinGateFilter} do it); the PIN screens call {@link #setPin} and
 * {@link #unlock}; critical actions call {@link #confirm} even inside the window.
 *
 * <p>Device ids are opaque strings the library issues ({@link #newDeviceId}) and the
 * client sends back on every request. Only their SHA-256 is stored.
 */
public class PinService {

    private static final Logger log = LoggerFactory.getLogger(PinService.class);
    private static final Pattern DEVICE_ID = Pattern.compile("[A-Za-z0-9_-]{16,128}");
    private static final SecureRandom RNG = new SecureRandom();

    private final PinStore pins;
    private final PinDeviceStore devices;
    private final PinSessionStore sessions;
    private final PinAuditLog audit;
    private final UnlockPolicy policy;
    private final PinHasher hasher;
    private final PinRules rules;
    private final PinProperties props;
    private final TokenGenerator tokens;
    private final Clock clock;
    private final Duration touchEvery;

    public PinService(PinStore pins, PinDeviceStore devices, PinSessionStore sessions, PinAuditLog audit,
                      UnlockPolicy policy, PinHasher hasher, PinProperties props, TokenGenerator tokens,
                      Clock clock) {
        props.validate();
        this.pins = pins;
        this.devices = devices;
        this.sessions = sessions;
        this.audit = audit;
        this.policy = policy == null ? UnlockPolicy.DENY_ALL : policy;
        this.hasher = hasher;
        this.rules = new PinRules(props.getLength(), props.getBlockedPins());
        this.props = props;
        this.tokens = tokens;
        this.clock = clock;
        Duration tenth = props.getIdleTimeout().dividedBy(10);
        this.touchEvery = tenth.compareTo(Duration.ofSeconds(30)) < 0 ? tenth : Duration.ofSeconds(30);
    }

    // ---------------------------------------------------------------- sessions

    /** A fresh device id for a client that has none; it stores it and sends it on every request. */
    public String newDeviceId() {
        return tokens.newToken();
    }

    /** Whether {@code deviceId} has the shape of an id this library issues. */
    public static boolean isValidDeviceId(String deviceId) {
        return deviceId != null && DEVICE_ID.matcher(deviceId).matches();
    }

    /**
     * Opens a session for a person who just logged in through Telegram. Call it from
     * the approve handler; the sid goes into the host's own token.
     */
    public PinSessionGrant openSession(long telegramId) {
        String sid = tokens.newToken();
        sessions.create(new PinSession(tokens.hash(sid), telegramId, now()));
        boolean pinSet = pins.find(telegramId).map(PinRecord::hasPin).orElse(false);
        return new PinSessionGrant(sid, pinSet);
    }

    /**
     * Decides whether a request may go through. Binds the device to the session on
     * the first call that names one; a different device later makes the sid invalid.
     * A missing or malformed device id never unlocks.
     */
    public PinCheck check(String sid, String deviceId) {
        Instant now = now();
        Optional<PinSession> session = liveSession(sid, now);
        if (session.isEmpty()) return PinCheck.invalid();
        long telegramId = session.get().getTelegramId();
        String deviceHash = null;
        if (isValidDeviceId(deviceId)) {
            deviceHash = tokens.hash(deviceId);
            if (!bindDevice(session.get(), deviceHash)) return PinCheck.invalid();
        }

        Optional<PinRecord> record = pins.find(telegramId);
        if (record.isEmpty() || !record.get().hasPin()) {
            return new PinCheck(PinStatus.PIN_NOT_SET, telegramId, false, null);
        }
        if (deviceHash == null) {
            return lockedOr(record.get(), telegramId, false, now);
        }

        Optional<PinDevice> device = devices.find(telegramId, deviceHash);
        boolean known = device.map(d -> d.getTrustedAt() != null).orElse(false);
        if (device.isPresent() && isOpen(device.get(), now)) {
            // An open window survives a lock someone else caused by guessing; see DECISIONS.md.
            if (device.get().getLastActiveAt().plus(touchEvery).isBefore(now)) {
                touch(telegramId, deviceHash, now);
            }
            return new PinCheck(PinStatus.UNLOCKED, telegramId, true, null);
        }
        return lockedOr(record.get(), telegramId, known, now);
    }

    /** Closes the session and the unlock window of its device. Unknown sids are ignored. */
    public void logout(String sid) {
        if (sid == null || sid.isBlank()) return;
        Instant now = now();
        sessions.update(tokens.hash(sid), s -> {
            if (s.getRevokedAt() == null) s.setRevokedAt(now);
            return s.copy();
        }).ifPresent(s -> {
            if (s.getDeviceHash() != null) {
                devices.update(s.getTelegramId(), s.getDeviceHash(), d -> {
                    d.closeWindow();
                    return null;
                });
            }
        });
    }

    /**
     * Revokes every session of {@code targetTelegramId} and closes all its unlock windows,
     * e.g. after the person reports a stolen Telegram account.
     *
     * @return how many sessions were revoked
     */
    public int revokeAllSessions(long actorTelegramId, long targetTelegramId) {
        Instant now = now();
        int n = sessions.revokeAll(targetTelegramId, null, now);
        devices.closeAllWindows(targetTelegramId);
        audit.append(new PinAuditEntry(PinAuditType.SESSIONS_REVOKED, actorTelegramId, targetTelegramId, now,
                String.valueOf(n)));
        return n;
    }

    // ---------------------------------------------------------------- PIN entry

    /**
     * Sets the first PIN, or changes it when {@code oldPin} is given. Unlocks this
     * device afterwards: the person just proved they know the PIN.
     *
     * @throws PinException {@code SESSION_INVALID}, {@code PIN_WEAK}, {@code PIN_ALREADY_SET}
     *         (a PIN exists and no old PIN was given), or any {@link #confirm} error for the old PIN
     */
    public void setPin(String sid, String deviceId, String oldPin, String newPin) {
        Instant now = now();
        PinSession session = requireSession(sid, deviceId, now);
        long telegramId = session.getTelegramId();
        rules.check(newPin);
        boolean exists = pins.find(telegramId).map(PinRecord::hasPin).orElse(false);
        if (exists) {
            if (oldPin == null) throw new PinException(PinError.PIN_ALREADY_SET);
            verify(telegramId, oldPin, now);
        }
        String hash = hasher.hash(newPin);
        Boolean stored = pins.update(telegramId, r -> {
            if (r.hasPin() != exists) return null; // another request set the first PIN meanwhile
            r.setPinHash(hash);
            r.setPinSetAt(now);
            r.clearLock();
            return Boolean.TRUE;
        });
        if (stored == null) {
            throw new PinException(PinError.PIN_ALREADY_SET);
        }
        audit.append(new PinAuditEntry(exists ? PinAuditType.PIN_CHANGED : PinAuditType.PIN_SET,
                telegramId, telegramId, now, null));
        openWindow(telegramId, session.getDeviceHash(), now);
    }

    /**
     * Checks the PIN and opens the unlock window on this device.
     *
     * @throws PinException {@code SESSION_INVALID}, {@code PIN_NOT_SET}, {@code PIN_LOCKED} or {@code PIN_WRONG}
     */
    public void unlock(String sid, String deviceId, String pin) {
        Instant now = now();
        PinSession session = requireSession(sid, deviceId, now);
        verify(session.getTelegramId(), pin, now);
        openWindow(session.getTelegramId(), session.getDeviceHash(), now);
    }

    /**
     * Step-up check for critical actions (changing email, rights, issuing unlock codes):
     * asks for the PIN even while the window is open. A correct PIN also refreshes the window.
     *
     * @return the session owner's telegram id
     * @throws PinException as {@link #unlock}
     */
    public long confirm(String sid, String deviceId, String pin) {
        unlock(sid, deviceId, pin);
        return sessions.find(tokens.hash(sid)).map(PinSession::getTelegramId)
                .orElseThrow(() -> new PinException(PinError.SESSION_INVALID));
    }

    // ---------------------------------------------------------------- admin unlock

    /**
     * Issues a one-time unlock code for {@code targetTelegramId}. The admin confirms
     * with their own PIN first, then the host's {@link UnlockPolicy} decides. A new code
     * replaces any earlier one. Hand it over in person or by phone, never via Telegram.
     *
     * @return the raw code; only its hash is stored
     * @throws PinException any {@link #confirm} error for the admin, {@code UNLOCK_NOT_ALLOWED}
     *         (policy said no, or admin and target are the same person), {@code PIN_NOT_SET} (target has no PIN)
     */
    public String issueUnlockCode(String adminSid, String adminDeviceId, String adminPin, long targetTelegramId) {
        long admin = confirm(adminSid, adminDeviceId, adminPin);
        if (admin == targetTelegramId || !policy.mayUnlock(admin, targetTelegramId, audit)) {
            throw new PinException(PinError.UNLOCK_NOT_ALLOWED);
        }
        if (!pins.find(targetTelegramId).map(PinRecord::hasPin).orElse(false)) {
            throw new PinException(PinError.PIN_NOT_SET);
        }
        Instant now = now();
        String code = randomDigits(props.getUnlockCodeLength());
        String hash = hasher.hash(code);
        pins.update(targetTelegramId, r -> {
            r.setUnlockCodeHash(hash);
            r.setUnlockCodeExpiresAt(now.plus(props.getUnlockCodeTtl()));
            r.setUnlockCodeAttempts(0);
            r.setUnlockCodeIssuedBy(admin);
            return null;
        });
        audit.append(new PinAuditEntry(PinAuditType.UNLOCK_CODE_ISSUED, admin, targetTelegramId, now, null));
        return code;
    }

    /**
     * Redeems an unlock code and sets a new PIN in one step. Clears the lock, revokes
     * every other session of the person, closes all their windows, and unlocks this device.
     *
     * @throws PinException {@code SESSION_INVALID}, {@code PIN_WEAK} (checked before the code,
     *         so a weak PIN never burns an attempt) or {@code UNLOCK_CODE_INVALID}
     */
    public void redeemUnlockCode(String sid, String deviceId, String code, String newPin) {
        Instant now = now();
        PinSession session = requireSession(sid, deviceId, now);
        long telegramId = session.getTelegramId();
        rules.check(newPin);
        if (!PinRules.isDigits(code, props.getUnlockCodeLength())) {
            throw new PinException(PinError.UNLOCK_CODE_INVALID);
        }
        if (pins.find(telegramId).map(r -> r.getUnlockCodeHash() == null).orElse(true)) {
            throw new PinException(PinError.UNLOCK_CODE_INVALID);
        }
        String newHash = hasher.hash(newPin);
        int max = props.getUnlockCodeMaxAttempts();
        Long issuer = pins.update(telegramId, r -> {
            if (r.getUnlockCodeHash() == null) return null;
            if (!now.isBefore(r.getUnlockCodeExpiresAt()) || r.getUnlockCodeAttempts() >= max) {
                r.clearUnlockCode();
                return null;
            }
            if (!hasher.matches(code, r.getUnlockCodeHash())) {
                r.setUnlockCodeAttempts(r.getUnlockCodeAttempts() + 1);
                if (r.getUnlockCodeAttempts() >= max) r.clearUnlockCode();
                return null;
            }
            Long by = r.getUnlockCodeIssuedBy();
            r.clearUnlockCode();
            r.clearLock();
            r.setPinHash(newHash);
            r.setPinSetAt(now);
            return by == null ? telegramId : by;
        });
        if (issuer == null) throw new PinException(PinError.UNLOCK_CODE_INVALID);

        int revoked = sessions.revokeAll(telegramId, session.getSidHash(), now);
        devices.closeAllWindows(telegramId);
        audit.append(new PinAuditEntry(PinAuditType.UNLOCKED, issuer, telegramId, now, null));
        audit.append(new PinAuditEntry(PinAuditType.SESSIONS_REVOKED, issuer, telegramId, now,
                String.valueOf(revoked)));
        openWindow(telegramId, session.getDeviceHash(), now);
    }

    /** How long a freshly issued unlock code stays valid, in seconds. */
    public long unlockCodeTtlSeconds() {
        return props.getUnlockCodeTtl().toSeconds();
    }

    /** Journal entries about this person since {@code since}, newest first. */
    public List<PinAuditEntry> history(long targetTelegramId, Instant since) {
        return audit.findByTarget(targetTelegramId, since);
    }

    /** Deletes expired sessions and ones revoked more than a day ago. */
    @Scheduled(cron = "${telegram.auth.pin.cleanup-cron:0 17 * * * *}")
    public void purge() {
        Instant now = now();
        int n = sessions.purge(now.minus(props.getSessionTtl()), now.minus(Duration.ofDays(1)));
        if (n > 0) log.info("pin sessions purged: {}", n);
    }

    // ---------------------------------------------------------------- internals

    private enum Verdict { OK, WRONG, LOCKED_NOW, LOCKED, NOT_SET, STALE }

    private record Outcome(Verdict verdict, Instant lockedUntil, boolean permanent) {}

    /**
     * Checks the PIN, counting wrong ones and locking per the configured steps. bcrypt runs
     * before the person's row is taken, so slow hashing never holds a lock or a DB connection;
     * the row is then judged only if the PIN did not change meanwhile.
     */
    private void verify(long telegramId, String pin, Instant now) {
        int per = props.getAttemptsPerStep();
        List<Duration> steps = props.getLockDurations();
        Outcome o;
        do {
            PinRecord seen = pins.find(telegramId).filter(PinRecord::hasPin)
                    .orElseThrow(() -> new PinException(PinError.PIN_NOT_SET));
            if (seen.isLocked(now)) {
                throw new PinException(PinError.PIN_LOCKED, seen.isLockedPermanently() ? null : seen.getLockedUntil());
            }
            String seenHash = seen.getPinHash();
            boolean match = pin != null && hasher.matches(pin, seenHash);
            o = pins.update(telegramId, r -> {
                if (!r.hasPin()) return new Outcome(Verdict.NOT_SET, null, false);
                if (r.isLocked(now)) return new Outcome(Verdict.LOCKED, r.getLockedUntil(), r.isLockedPermanently());
                if (!seenHash.equals(r.getPinHash())) return new Outcome(Verdict.STALE, null, false);
                if (match) {
                    r.clearLock();
                    return new Outcome(Verdict.OK, null, false);
                }
                r.setFailedAttempts(r.getFailedAttempts() + 1);
                if (r.getFailedAttempts() % per != 0) return new Outcome(Verdict.WRONG, null, false);
                int step = r.getFailedAttempts() / per;
                if (step <= steps.size()) {
                    r.setLockedUntil(now.plus(steps.get(step - 1)));
                    return new Outcome(Verdict.LOCKED_NOW, r.getLockedUntil(), false);
                }
                r.setLockedPermanently(true);
                r.setLockedUntil(null);
                return new Outcome(Verdict.LOCKED_NOW, null, true);
            });
        } while (o.verdict() == Verdict.STALE);
        switch (o.verdict()) {
            case OK, STALE -> { }
            case NOT_SET -> throw new PinException(PinError.PIN_NOT_SET);
            case WRONG -> throw new PinException(PinError.PIN_WRONG);
            case LOCKED -> throw new PinException(PinError.PIN_LOCKED, o.permanent() ? null : o.lockedUntil());
            case LOCKED_NOW -> {
                audit.append(new PinAuditEntry(o.permanent() ? PinAuditType.LOCKED_PERMANENTLY : PinAuditType.LOCKED,
                        telegramId, telegramId, now, o.permanent() ? null : o.lockedUntil().toString()));
                log.warn("pin locked for telegramId={} {}", telegramId,
                        o.permanent() ? "until an admin unlocks it" : "until " + o.lockedUntil());
                throw new PinException(PinError.PIN_LOCKED, o.lockedUntil());
            }
        }
    }

    private PinCheck lockedOr(PinRecord record, long telegramId, boolean known, Instant now) {
        if (record.isLocked(now)) {
            return new PinCheck(PinStatus.LOCKED, telegramId, known,
                    record.isLockedPermanently() ? null : record.getLockedUntil());
        }
        return new PinCheck(PinStatus.PIN_REQUIRED, telegramId, known, null);
    }

    private boolean isOpen(PinDevice d, Instant now) {
        return d.isUnlocked(now, props.getIdleTimeout(), props.getMaxUnlockWindow());
    }

    private void touch(long telegramId, String deviceHash, Instant now) {
        devices.update(telegramId, deviceHash, d -> {
            if (isOpen(d, now)) d.setLastActiveAt(now);
            return null;
        });
    }

    private void openWindow(long telegramId, String deviceHash, Instant now) {
        devices.update(telegramId, deviceHash, d -> {
            if (d.getFirstSeenAt() == null) d.setFirstSeenAt(now);
            if (d.getTrustedAt() == null) d.setTrustedAt(now);
            d.setUnlockedAt(now);
            d.setLastActiveAt(now);
            return null;
        });
    }

    /** A live session bound to this device; a PIN can only be entered with a valid device id. */
    private PinSession requireSession(String sid, String deviceId, Instant now) {
        PinSession s = liveSession(sid, now).orElseThrow(() -> new PinException(PinError.SESSION_INVALID));
        if (!isValidDeviceId(deviceId)) throw new PinException(PinError.SESSION_INVALID);
        String deviceHash = tokens.hash(deviceId);
        if (!bindDevice(s, deviceHash)) throw new PinException(PinError.SESSION_INVALID);
        s.setDeviceHash(deviceHash);
        return s;
    }

    private Optional<PinSession> liveSession(String sid, Instant now) {
        if (sid == null || sid.isBlank() || sid.length() > 256) return Optional.empty();
        return sessions.find(tokens.hash(sid)).filter(s -> s.isLive(now, props.getSessionTtl()));
    }

    /** Binds the device once; {@code false} when the session already belongs to another device. */
    private boolean bindDevice(PinSession session, String deviceHash) {
        if (deviceHash.equals(session.getDeviceHash())) return true;
        if (session.getDeviceHash() != null) return false;
        return sessions.update(session.getSidHash(), s -> {
            if (s.getDeviceHash() == null) s.setDeviceHash(deviceHash);
            return deviceHash.equals(s.getDeviceHash());
        }).orElse(false);
    }

    private static String randomDigits(int n) {
        StringBuilder sb = new StringBuilder(n);
        for (int i = 0; i < n; i++) sb.append((char) ('0' + RNG.nextInt(10)));
        return sb.toString();
    }

    private Instant now() {
        return clock.instant();
    }
}
