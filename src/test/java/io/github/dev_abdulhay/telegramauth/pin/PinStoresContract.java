package io.github.dev_abdulhay.telegramauth.pin;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Behaviour every set of PIN stores must share; in-memory and JPA tests extend it. */
public abstract class PinStoresContract {

    protected abstract PinStore pins();

    protected abstract PinDeviceStore devices();

    protected abstract PinSessionStore sessions();

    protected abstract PinAuditLog audit();

    /** Truncated so stores with microsecond columns compare equal. */
    private static final Instant T0 = Instant.parse("2026-12-15T10:00:00Z");

    private static final String HASH_A = "a".repeat(64);
    private static final String HASH_B = "b".repeat(64);

    @Test
    void pinRecordRoundTripsEveryField() {
        assertThat(pins().find(1L)).isEmpty();
        pins().update(1L, r -> {
            r.setPinHash("$2a$04$hash");
            r.setPinSetAt(T0);
            r.setFailedAttempts(3);
            r.setLockedUntil(T0.plus(Duration.ofHours(1)));
            r.setLockedPermanently(true);
            r.setUnlockCodeHash("$2a$04$code");
            r.setUnlockCodeExpiresAt(T0.plus(Duration.ofMinutes(15)));
            r.setUnlockCodeAttempts(2);
            r.setUnlockCodeIssuedBy(9L);
            return null;
        });
        PinRecord r = pins().find(1L).orElseThrow();
        assertThat(r.getPinHash()).isEqualTo("$2a$04$hash");
        assertThat(r.getPinSetAt()).isEqualTo(T0);
        assertThat(r.getFailedAttempts()).isEqualTo(3);
        assertThat(r.getLockedUntil()).isEqualTo(T0.plus(Duration.ofHours(1)));
        assertThat(r.isLockedPermanently()).isTrue();
        assertThat(r.getUnlockCodeHash()).isEqualTo("$2a$04$code");
        assertThat(r.getUnlockCodeExpiresAt()).isEqualTo(T0.plus(Duration.ofMinutes(15)));
        assertThat(r.getUnlockCodeAttempts()).isEqualTo(2);
        assertThat(r.getUnlockCodeIssuedBy()).isEqualTo(9L);
    }

    @Test
    void pinUpdateReturnsTheChangeResultAndHandsOutCopies() {
        String result = pins().update(2L, r -> "x");
        assertThat(result).isEqualTo("x");
        PinRecord copy = pins().find(2L).orElseThrow();
        copy.setFailedAttempts(99);
        assertThat(pins().find(2L).orElseThrow().getFailedAttempts()).isZero();
    }

    @Test
    void concurrentPinUpdatesAreSerialised() throws Exception {
        pins().update(3L, r -> null);
        int threads = 8;
        int each = 10;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<?>> done = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            done.add(pool.submit(() -> {
                go.await();
                for (int j = 0; j < each; j++) {
                    pins().update(3L, r -> {
                        r.setFailedAttempts(r.getFailedAttempts() + 1);
                        return null;
                    });
                }
                return null;
            }));
        }
        go.countDown();
        for (Future<?> f : done) f.get(30, TimeUnit.SECONDS);
        pool.shutdownNow();
        assertThat(pins().find(3L).orElseThrow().getFailedAttempts()).isEqualTo(threads * each);
    }

    @Test
    void concurrentFirstWritesForOnePersonNeitherOverwriteNorLoseEachOther() throws Exception {
        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Boolean>> firsts = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            String hash = "$2a$04$thread" + i;
            firsts.add(pool.submit(() -> {
                go.await();
                // the first-PIN guard of PinService.setPin: only a record without a PIN may take one
                return pins().update(4L, r -> {
                    if (r.hasPin()) return false;
                    r.setPinHash(hash);
                    return true;
                });
            }));
        }
        go.countDown();
        int winners = 0;
        for (Future<Boolean> f : firsts) if (f.get(30, TimeUnit.SECONDS)) winners++;
        pool.shutdownNow();
        assertThat(winners).isEqualTo(1);
    }

    @Test
    void devicesAreKeyedByPersonAndDevice() {
        devices().update(1L, HASH_A, d -> {
            d.setFirstSeenAt(T0);
            d.setTrustedAt(T0);
            d.setUnlockedAt(T0);
            d.setLastActiveAt(T0.plusSeconds(60));
            return null;
        });
        devices().update(2L, HASH_A, d -> {
            d.setUnlockedAt(T0);
            return null;
        });
        PinDevice d = devices().find(1L, HASH_A).orElseThrow();
        assertThat(d.getFirstSeenAt()).isEqualTo(T0);
        assertThat(d.getTrustedAt()).isEqualTo(T0);
        assertThat(d.getUnlockedAt()).isEqualTo(T0);
        assertThat(d.getLastActiveAt()).isEqualTo(T0.plusSeconds(60));
        assertThat(devices().find(1L, HASH_B)).isEmpty();

        devices().closeAllWindows(1L);
        assertThat(devices().find(1L, HASH_A).orElseThrow().getUnlockedAt()).isNull();
        assertThat(devices().find(1L, HASH_A).orElseThrow().getTrustedAt()).isEqualTo(T0);
        assertThat(devices().find(2L, HASH_A).orElseThrow().getUnlockedAt()).isEqualTo(T0);
    }

    @Test
    void sessionsCreateUpdateRevokeAndPurge() {
        sessions().create(new PinSession(HASH_A, 1L, T0));
        sessions().create(new PinSession(HASH_B, 1L, T0.plus(Duration.ofDays(5))));
        String other = "c".repeat(64);
        sessions().create(new PinSession(other, 2L, T0));
        assertThatThrownBy(() -> sessions().create(new PinSession(HASH_A, 1L, T0))).isInstanceOf(RuntimeException.class);

        assertThat(sessions().update(HASH_A, s -> {
            s.setDeviceHash("d".repeat(64));
            return true;
        })).contains(true);
        assertThat(sessions().update("e".repeat(64), s -> true)).isEmpty();
        assertThat(sessions().find(HASH_A).orElseThrow().getDeviceHash()).isEqualTo("d".repeat(64));
        assertThat(sessions().find(HASH_A).orElseThrow().getCreatedAt()).isEqualTo(T0);

        Instant at = T0.plus(Duration.ofDays(6));
        assertThat(sessions().revokeAll(1L, HASH_B, at)).isEqualTo(1);
        assertThat(sessions().find(HASH_A).orElseThrow().getRevokedAt()).isEqualTo(at);
        assertThat(sessions().find(HASH_B).orElseThrow().getRevokedAt()).isNull();
        assertThat(sessions().find(other).orElseThrow().getRevokedAt()).isNull();
        assertThat(sessions().revokeAll(1L, null, at)).isEqualTo(1);

        // HASH_A revoked at day 6, other created at day 0; HASH_B revoked at day 6 too
        assertThat(sessions().purge(T0.plus(Duration.ofDays(1)), T0)).isEqualTo(2); // other + HASH_A by createdAt
        assertThat(sessions().find(HASH_B)).isPresent();
        assertThat(sessions().purge(T0, at.plusSeconds(1))).isEqualTo(1);
        assertThat(sessions().find(HASH_B)).isEmpty();
    }

    @Test
    void auditIsQueriedByTargetAndActorNewestFirst() {
        audit().append(new PinAuditEntry(PinAuditType.LOCKED, 1L, 1L, T0, "until"));
        audit().append(new PinAuditEntry(PinAuditType.UNLOCK_CODE_ISSUED, 7L, 1L, T0.plusSeconds(10), null));
        audit().append(new PinAuditEntry(PinAuditType.UNLOCKED, 7L, 1L, T0.plusSeconds(20), null));
        audit().append(new PinAuditEntry(PinAuditType.UNLOCK_CODE_ISSUED, 7L, 2L, T0.plusSeconds(30), null));

        assertThat(audit().findByTarget(1L, T0)).extracting(PinAuditEntry::type)
                .containsExactly(PinAuditType.UNLOCKED, PinAuditType.UNLOCK_CODE_ISSUED, PinAuditType.LOCKED);
        assertThat(audit().findByTarget(1L, T0.plusSeconds(10))).hasSize(2);
        assertThat(audit().findByActor(7L, T0)).extracting(PinAuditEntry::targetTelegramId)
                .containsExactly(2L, 1L, 1L);
        PinAuditEntry first = audit().findByTarget(1L, T0).get(2);
        assertThat(first.detail()).isEqualTo("until");
        assertThat(first.at().truncatedTo(ChronoUnit.MICROS)).isEqualTo(T0);
    }
}
