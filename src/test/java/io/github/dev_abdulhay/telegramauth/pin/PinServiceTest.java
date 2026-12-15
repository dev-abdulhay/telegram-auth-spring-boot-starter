package io.github.dev_abdulhay.telegramauth.pin;

import io.github.dev_abdulhay.telegramauth.security.TokenGenerator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PinServiceTest {

    static final long USER = 100L;
    static final long ADMIN = 200L;
    static final String PIN = "482915";
    static final String OTHER_PIN = "730264";

    /** Settable clock shared by the service and the test. */
    static final class TestClock extends Clock {
        Instant now = Instant.parse("2026-12-15T10:00:00Z");

        void advance(Duration d) { now = now.plus(d); }

        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    TestClock clock;
    PinStore pins;
    PinDeviceStore devices;
    PinSessionStore sessions;
    PinAuditLog audit;
    PinProperties props;
    UnlockPolicy policy;
    PinService service;
    TokenGenerator tokens = new TokenGenerator();

    String device;

    @BeforeEach
    void setUp() {
        clock = new TestClock();
        pins = new InMemoryPinStore();
        devices = new InMemoryPinDeviceStore();
        sessions = new InMemoryPinSessionStore();
        audit = new InMemoryPinAuditLog();
        props = new PinProperties();
        policy = UnlockPolicy.DENY_ALL;
        device = tokens.newToken();
        build();
    }

    void build() {
        service = new PinService(pins, devices, sessions, audit, (a, t, h) -> policy.mayUnlock(a, t, h),
                new SpringCryptoPinHasher(new BCryptPasswordEncoder(4)), props, tokens, clock);
    }

    /** A session with a PIN set from {@link #device}, window open. */
    String loggedInWithPin(long user) {
        String sid = service.openSession(user).sid();
        service.setPin(sid, device, null, PIN);
        return sid;
    }

    PinError errorOf(Runnable r) {
        try {
            r.run();
        } catch (PinException e) {
            return e.getError();
        }
        throw new AssertionError("expected a PinException");
    }

    // ------------------------------------------------------------ sessions and window

    @Test
    void newPersonHasNoPinUntilTheySetOne() {
        PinSessionGrant grant = service.openSession(USER);
        assertThat(grant.pinSet()).isFalse();
        assertThat(service.check(grant.sid(), device).status()).isEqualTo(PinStatus.PIN_NOT_SET);

        service.setPin(grant.sid(), device, null, PIN);

        PinCheck check = service.check(grant.sid(), device);
        assertThat(check.status()).isEqualTo(PinStatus.UNLOCKED);
        assertThat(check.knownDevice()).isTrue();
        assertThat(check.telegramId()).isEqualTo(USER);
        assertThat(service.openSession(USER).pinSet()).isTrue();
        assertThat(audit.findByTarget(USER, Instant.EPOCH)).extracting(PinAuditEntry::type)
                .containsExactly(PinAuditType.PIN_SET);
    }

    @Test
    void unknownOrMalformedSidIsInvalid() {
        assertThat(service.check("nope", device).status()).isEqualTo(PinStatus.SESSION_INVALID);
        assertThat(service.check(null, device).status()).isEqualTo(PinStatus.SESSION_INVALID);
        assertThat(service.check("x".repeat(300), device).status()).isEqualTo(PinStatus.SESSION_INVALID);
    }

    @Test
    void sessionIsBoundToTheFirstDeviceThatUsesIt() {
        String sid = loggedInWithPin(USER);
        String stranger = tokens.newToken();

        assertThat(service.check(sid, stranger).status()).isEqualTo(PinStatus.SESSION_INVALID);
        assertThat(errorOf(() -> service.unlock(sid, stranger, PIN))).isEqualTo(PinError.SESSION_INVALID);
        assertThat(service.check(sid, device).status()).isEqualTo(PinStatus.UNLOCKED);
    }

    @Test
    void missingOrMalformedDeviceIdNeverUnlocks() {
        String sid = loggedInWithPin(USER);
        assertThat(service.check(sid, null).status()).isEqualTo(PinStatus.PIN_REQUIRED);
        assertThat(service.check(sid, "short").status()).isEqualTo(PinStatus.PIN_REQUIRED);
        assertThat(errorOf(() -> service.unlock(sid, null, PIN))).isEqualTo(PinError.SESSION_INVALID);
    }

    @Test
    void windowClosesAfterIdleTimeoutAndReopensWithThePin() {
        String sid = loggedInWithPin(USER);
        clock.advance(Duration.ofMinutes(14));
        assertThat(service.check(sid, device).status()).isEqualTo(PinStatus.UNLOCKED);
        clock.advance(Duration.ofMinutes(14)); // 14 min after the last activity, still open
        assertThat(service.check(sid, device).status()).isEqualTo(PinStatus.UNLOCKED);
        clock.advance(Duration.ofMinutes(16));
        assertThat(service.check(sid, device).status()).isEqualTo(PinStatus.PIN_REQUIRED);

        service.unlock(sid, device, PIN);
        assertThat(service.check(sid, device).status()).isEqualTo(PinStatus.UNLOCKED);
    }

    @Test
    void windowNeverOutlivesTheHardMaximumEvenWhenActive() {
        String sid = loggedInWithPin(USER);
        for (int i = 0; i < 47; i++) { // 47 x 10 min = 7h50m
            clock.advance(Duration.ofMinutes(10));
            assertThat(service.check(sid, device).status()).isEqualTo(PinStatus.UNLOCKED);
        }
        clock.advance(Duration.ofMinutes(10)); // 8h
        assertThat(service.check(sid, device).status()).isEqualTo(PinStatus.PIN_REQUIRED);
    }

    @Test
    void newLoginOnAnUnlockedDeviceKeepsTheWindowButANewDeviceAsksAtOnce() {
        loggedInWithPin(USER);

        String again = service.openSession(USER).sid();
        assertThat(service.check(again, device).status()).isEqualTo(PinStatus.UNLOCKED);

        String elsewhere = service.openSession(USER).sid();
        PinCheck check = service.check(elsewhere, tokens.newToken());
        assertThat(check.status()).isEqualTo(PinStatus.PIN_REQUIRED);
        assertThat(check.knownDevice()).isFalse();
    }

    @Test
    void logoutRevokesTheSessionAndClosesTheDeviceWindow() {
        String sid = loggedInWithPin(USER);
        service.logout(sid);

        assertThat(service.check(sid, device).status()).isEqualTo(PinStatus.SESSION_INVALID);
        String next = service.openSession(USER).sid();
        PinCheck check = service.check(next, device);
        assertThat(check.status()).isEqualTo(PinStatus.PIN_REQUIRED);
        assertThat(check.knownDevice()).isTrue();
    }

    @Test
    void revokeAllSessionsEndsEverySessionAndWindow() {
        String a = loggedInWithPin(USER);
        String b = service.openSession(USER).sid();
        service.check(b, device);

        assertThat(service.revokeAllSessions(ADMIN, USER)).isEqualTo(2);
        assertThat(service.check(a, device).status()).isEqualTo(PinStatus.SESSION_INVALID);
        assertThat(service.check(b, device).status()).isEqualTo(PinStatus.SESSION_INVALID);
        assertThat(service.check(service.openSession(USER).sid(), device).status())
                .isEqualTo(PinStatus.PIN_REQUIRED);
    }

    @Test
    void sessionExpiresAfterItsTtlAndIsPurged() {
        String sid = loggedInWithPin(USER);
        clock.advance(Duration.ofDays(30).plusSeconds(1));
        assertThat(service.check(sid, device).status()).isEqualTo(PinStatus.SESSION_INVALID);
        service.purge();
        assertThat(sessions.find(tokens.hash(sid))).isEmpty();
    }

    // ------------------------------------------------------------ PIN rules and changes

    @Test
    void weakPinsAreRefused() {
        String sid = service.openSession(USER).sid();
        for (String weak : List.of("000000", "123456", "654321", "890123", "121212", "12345", "1234567",
                "12a456", "")) {
            assertThat(errorOf(() -> service.setPin(sid, device, null, weak))).as(weak).isEqualTo(PinError.PIN_WEAK);
        }
        assertThat(errorOf(() -> service.setPin(sid, device, null, null))).isEqualTo(PinError.PIN_WEAK);
    }

    @Test
    void extraBlockedPinsAndShorterLengthAreConfigurable() {
        props.setLength(4);
        props.setBlockedPins(List.of("2580"));
        build();
        String sid = service.openSession(USER).sid();
        assertThat(errorOf(() -> service.setPin(sid, device, null, "2580"))).isEqualTo(PinError.PIN_WEAK);
        service.setPin(sid, device, null, "2591");
        assertThat(service.check(sid, device).isUnlocked()).isTrue();
    }

    @Test
    void changingThePinNeedsTheOldOne() {
        String sid = loggedInWithPin(USER);
        assertThat(errorOf(() -> service.setPin(sid, device, null, OTHER_PIN))).isEqualTo(PinError.PIN_ALREADY_SET);
        assertThat(errorOf(() -> service.setPin(sid, device, "111111", OTHER_PIN))).isEqualTo(PinError.PIN_WRONG);

        service.setPin(sid, device, PIN, OTHER_PIN);

        clock.advance(Duration.ofHours(9));
        assertThat(errorOf(() -> service.unlock(sid, device, PIN))).isEqualTo(PinError.PIN_WRONG);
        service.unlock(sid, device, OTHER_PIN);
        assertThat(audit.findByTarget(USER, Instant.EPOCH)).extracting(PinAuditEntry::type)
                .contains(PinAuditType.PIN_CHANGED);
    }

    @Test
    void confirmAsksForThePinEvenInsideTheWindow() {
        String sid = loggedInWithPin(USER);
        assertThat(errorOf(() -> service.confirm(sid, device, OTHER_PIN))).isEqualTo(PinError.PIN_WRONG);
        assertThat(service.confirm(sid, device, PIN)).isEqualTo(USER);
    }

    @Test
    void pinIsStoredOnlyAsASlowHash() {
        loggedInWithPin(USER);
        String stored = pins.find(USER).orElseThrow().getPinHash();
        assertThat(stored).doesNotContain(PIN).startsWith("$2");
    }

    // ------------------------------------------------------------ locks

    @Test
    void locksGrowOneHourThenADayThenUntilAnAdminUnlocks() {
        String sid = loggedInWithPin(USER);
        Instant start = clock.instant();

        for (int i = 0; i < 4; i++) {
            assertThat(errorOf(() -> service.unlock(sid, device, OTHER_PIN))).isEqualTo(PinError.PIN_WRONG);
        }
        PinException first = catchLock(() -> service.unlock(sid, device, OTHER_PIN));
        assertThat(first.getLockedUntil()).isEqualTo(start.plus(Duration.ofHours(1)));
        // the right PIN does not help while locked
        assertThat(errorOf(() -> service.unlock(sid, device, PIN))).isEqualTo(PinError.PIN_LOCKED);
        assertThat(service.check(service.openSession(USER).sid(), tokens.newToken()).status())
                .isEqualTo(PinStatus.LOCKED);

        clock.advance(Duration.ofHours(1));
        for (int i = 0; i < 4; i++) {
            assertThat(errorOf(() -> service.unlock(sid, device, OTHER_PIN))).isEqualTo(PinError.PIN_WRONG);
        }
        PinException second = catchLock(() -> service.unlock(sid, device, OTHER_PIN));
        assertThat(second.getLockedUntil()).isEqualTo(clock.instant().plus(Duration.ofDays(1)));

        clock.advance(Duration.ofDays(1));
        for (int i = 0; i < 4; i++) {
            assertThat(errorOf(() -> service.unlock(sid, device, OTHER_PIN))).isEqualTo(PinError.PIN_WRONG);
        }
        PinException third = catchLock(() -> service.unlock(sid, device, OTHER_PIN));
        assertThat(third.getLockedUntil()).isNull();

        clock.advance(Duration.ofDays(365));
        String yearLater = service.openSession(USER).sid();
        assertThat(errorOf(() -> service.unlock(yearLater, device, PIN))).isEqualTo(PinError.PIN_LOCKED);
        assertThat(audit.findByTarget(USER, Instant.EPOCH)).extracting(PinAuditEntry::type)
                .containsSubsequence(PinAuditType.LOCKED_PERMANENTLY, PinAuditType.LOCKED, PinAuditType.LOCKED);
    }

    @Test
    void aCorrectPinResetsTheCounter() {
        String sid = loggedInWithPin(USER);
        for (int i = 0; i < 4; i++) errorOf(() -> service.unlock(sid, device, OTHER_PIN));
        service.unlock(sid, device, PIN);
        for (int i = 0; i < 4; i++) {
            assertThat(errorOf(() -> service.unlock(sid, device, OTHER_PIN))).isEqualTo(PinError.PIN_WRONG);
        }
    }

    @Test
    void aNewSessionDoesNotResetTheCounter() {
        loggedInWithPin(USER);
        for (int i = 0; i < 4; i++) {
            String fresh = service.openSession(USER).sid();
            errorOf(() -> service.unlock(fresh, tokens.newToken(), OTHER_PIN));
        }
        String fifth = service.openSession(USER).sid();
        assertThat(errorOf(() -> service.unlock(fifth, tokens.newToken(), OTHER_PIN))).isEqualTo(PinError.PIN_LOCKED);
    }

    @Test
    void anOpenWindowSurvivesALockCausedElsewhere() {
        String sid = loggedInWithPin(USER);
        for (int i = 0; i < 5; i++) {
            String attacker = service.openSession(USER).sid();
            errorOf(() -> service.unlock(attacker, tokens.newToken(), OTHER_PIN));
        }
        assertThat(service.check(sid, device).status()).isEqualTo(PinStatus.UNLOCKED);
    }

    @Test
    void concurrentWrongPinsAreAllCounted() throws Exception {
        String sid = loggedInWithPin(USER);
        int threads = 16;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<PinError>> results = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            results.add(pool.submit(() -> {
                go.await();
                return errorOf(() -> service.unlock(sid, device, OTHER_PIN));
            }));
        }
        go.countDown();
        long wrong = 0;
        for (Future<PinError> f : results) {
            if (f.get(10, TimeUnit.SECONDS) == PinError.PIN_WRONG) wrong++;
        }
        pool.shutdownNow();
        assertThat(wrong).isEqualTo(4);
        assertThat(pins.find(USER).orElseThrow().getFailedAttempts()).isEqualTo(5);
    }

    // ------------------------------------------------------------ admin unlock

    @Test
    void codesNeedThePolicyAndNeverSelf() {
        loggedInWithPin(USER);
        String admin = loggedInWithPin(ADMIN);
        assertThat(errorOf(() -> service.issueUnlockCode(admin, device, PIN, USER)))
                .isEqualTo(PinError.UNLOCK_NOT_ALLOWED);

        policy = (a, t, h) -> true;
        assertThat(errorOf(() -> service.issueUnlockCode(admin, device, PIN, ADMIN)))
                .isEqualTo(PinError.UNLOCK_NOT_ALLOWED);
        assertThat(errorOf(() -> service.issueUnlockCode(admin, device, OTHER_PIN, USER)))
                .isEqualTo(PinError.PIN_WRONG);
        assertThat(errorOf(() -> service.issueUnlockCode(admin, device, PIN, 999L)))
                .isEqualTo(PinError.PIN_NOT_SET);
        assertThat(service.issueUnlockCode(admin, device, PIN, USER)).matches("\\d{8}");
    }

    @Test
    void redeemingACodeClearsTheLockSetsANewPinAndRevokesOtherSessions() {
        String old = loggedInWithPin(USER);
        for (int i = 0; i < 15; i++) {
            try {
                service.unlock(old, device, OTHER_PIN);
            } catch (PinException e) {
                if (e.getError() == PinError.PIN_LOCKED) clock.advance(Duration.ofDays(2));
            }
        }
        assertThat(pins.find(USER).orElseThrow().isLockedPermanently()).isTrue();

        policy = (a, t, h) -> true;
        String admin = loggedInWithPin(ADMIN);
        String code = service.issueUnlockCode(admin, device, PIN, USER);

        String phone = tokens.newToken();
        String fresh = service.openSession(USER).sid();
        assertThat(errorOf(() -> service.redeemUnlockCode(fresh, phone, code, "123456"))).isEqualTo(PinError.PIN_WEAK);
        service.redeemUnlockCode(fresh, phone, code, OTHER_PIN);

        assertThat(service.check(fresh, phone).status()).isEqualTo(PinStatus.UNLOCKED);
        assertThat(service.check(old, device).status()).isEqualTo(PinStatus.SESSION_INVALID);
        PinRecord rec = pins.find(USER).orElseThrow();
        assertThat(rec.isLocked(clock.instant())).isFalse();
        assertThat(rec.getFailedAttempts()).isZero();
        assertThat(rec.getUnlockCodeHash()).isNull();

        List<PinAuditEntry> history = service.history(USER, Instant.EPOCH);
        assertThat(history).extracting(PinAuditEntry::type)
                .contains(PinAuditType.UNLOCK_CODE_ISSUED, PinAuditType.UNLOCKED, PinAuditType.SESSIONS_REVOKED);
        assertThat(history).filteredOn(e -> e.type() == PinAuditType.UNLOCKED)
                .extracting(PinAuditEntry::actorTelegramId).containsExactly(ADMIN);

        // single use
        String later = service.openSession(USER).sid();
        assertThat(errorOf(() -> service.redeemUnlockCode(later, phone, code, "730265")))
                .isEqualTo(PinError.UNLOCK_CODE_INVALID);
    }

    @Test
    void aCodeBurnsAfterTooManyWrongGuessesAndExpires() {
        loggedInWithPin(USER);
        policy = (a, t, h) -> true;
        String admin = loggedInWithPin(ADMIN);
        String code = service.issueUnlockCode(admin, device, PIN, USER);
        String wrong = code.equals("00000000") ? "11111111" : "00000000";

        String sid = service.openSession(USER).sid();
        for (int i = 0; i < 5; i++) {
            assertThat(errorOf(() -> service.redeemUnlockCode(sid, device, wrong, OTHER_PIN)))
                    .isEqualTo(PinError.UNLOCK_CODE_INVALID);
        }
        assertThat(errorOf(() -> service.redeemUnlockCode(sid, device, code, OTHER_PIN)))
                .isEqualTo(PinError.UNLOCK_CODE_INVALID);

        String second = service.issueUnlockCode(admin, device, PIN, USER);
        clock.advance(Duration.ofMinutes(15));
        assertThat(errorOf(() -> service.redeemUnlockCode(sid, device, second, OTHER_PIN)))
                .isEqualTo(PinError.UNLOCK_CODE_INVALID);
    }

    @Test
    void aNewCodeReplacesTheOldOne() {
        loggedInWithPin(USER);
        policy = (a, t, h) -> true;
        String admin = loggedInWithPin(ADMIN);
        String first = service.issueUnlockCode(admin, device, PIN, USER);
        String second = service.issueUnlockCode(admin, device, PIN, USER);
        String sid = service.openSession(USER).sid();
        if (!first.equals(second)) {
            assertThat(errorOf(() -> service.redeemUnlockCode(sid, device, first, OTHER_PIN)))
                    .isEqualTo(PinError.UNLOCK_CODE_INVALID);
        }
        service.redeemUnlockCode(sid, device, second, OTHER_PIN);
    }

    @Test
    void policySeesTheJournal() {
        loggedInWithPin(USER);
        String admin = loggedInWithPin(ADMIN);
        // one code per person per month
        policy = (a, t, h) -> h.findByTarget(t, clock.instant().minus(Duration.ofDays(30))).stream()
                .noneMatch(e -> e.type() == PinAuditType.UNLOCK_CODE_ISSUED);
        service.issueUnlockCode(admin, device, PIN, USER);
        assertThat(errorOf(() -> service.issueUnlockCode(admin, device, PIN, USER)))
                .isEqualTo(PinError.UNLOCK_NOT_ALLOWED);
        clock.advance(Duration.ofDays(31));
        String nextMonth = service.openSession(ADMIN).sid();
        assertThat(service.issueUnlockCode(nextMonth, device, PIN, USER)).hasSize(8);
    }

    @Test
    void invalidSettingsFailFast() {
        props.setLength(3);
        assertThatThrownBy(this::build).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("telegram.auth.pin.length");
    }

    private static PinException catchLock(Runnable r) {
        try {
            r.run();
        } catch (PinException e) {
            assertThat(e.getError()).isEqualTo(PinError.PIN_LOCKED);
            return e;
        }
        throw new AssertionError("expected PIN_LOCKED");
    }

    /** Store that marks the thread while it holds a person's row. */
    static final class FlaggingPinStore implements PinStore {
        final PinStore inner = new InMemoryPinStore();
        final ThreadLocal<Boolean> inUpdate = ThreadLocal.withInitial(() -> false);

        @Override public java.util.Optional<PinRecord> find(long id) { return inner.find(id); }

        @Override public <T> T update(long id, java.util.function.Function<PinRecord, T> change) {
            inUpdate.set(true);
            try {
                return inner.update(id, change);
            } finally {
                inUpdate.set(false);
            }
        }
    }

    /** bcrypt with a hook that runs before each match. */
    static final class HookedHasher implements PinHasher {
        final PinHasher inner = new SpringCryptoPinHasher(new BCryptPasswordEncoder(4));
        Runnable beforeMatch = () -> { };

        @Override public String hash(String raw) { return inner.hash(raw); }

        @Override public boolean matches(String raw, String hash) {
            beforeMatch.run();
            return inner.matches(raw, hash);
        }
    }

    @Test
    void pinIsCheckedWithoutHoldingThePersonsRow() {
        FlaggingPinStore flagging = new FlaggingPinStore();
        HookedHasher hasher = new HookedHasher();
        hasher.beforeMatch = () -> assertThat(flagging.inUpdate.get()).as("bcrypt inside the row lock").isFalse();
        service = new PinService(flagging, devices, sessions, audit, policy, hasher, props, tokens, clock);
        String sid = loggedInWithPin(USER);

        service.unlock(sid, device, PIN);
        assertThat(errorOf(() -> service.unlock(sid, device, OTHER_PIN))).isEqualTo(PinError.PIN_WRONG);
        service.confirm(sid, device, PIN);
    }

    @Test
    void aPinChangedDuringTheCheckIsJudgedAgainstTheNewOne() {
        HookedHasher hasher = new HookedHasher();
        service = new PinService(pins, devices, sessions, audit, policy, hasher, props, tokens, clock);
        String sid = loggedInWithPin(USER);
        String newHash = hasher.hash(OTHER_PIN);
        boolean[] changed = {false};
        hasher.beforeMatch = () -> {
            if (!changed[0]) {
                changed[0] = true;
                pins.update(USER, r -> { r.setPinHash(newHash); return null; });
            }
        };

        assertThat(errorOf(() -> service.unlock(sid, device, PIN))).isEqualTo(PinError.PIN_WRONG);
        assertThat(pins.find(USER).orElseThrow().getFailedAttempts()).isEqualTo(1);
        service.unlock(sid, device, OTHER_PIN);
    }
}
