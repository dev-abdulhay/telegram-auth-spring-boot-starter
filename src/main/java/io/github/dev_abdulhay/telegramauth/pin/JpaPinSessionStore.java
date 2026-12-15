package io.github.dev_abdulhay.telegramauth.pin;

import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;

import static io.github.dev_abdulhay.telegramauth.pin.PinTimes.fromDb;
import static io.github.dev_abdulhay.telegramauth.pin.PinTimes.toDb;

/** {@link PinSessionStore} on JPA; {@link #update} locks the row for the read-modify-write. */
public class JpaPinSessionStore<E extends BasePinSession> implements PinSessionStore {

    private final BasePinSessionRepository<E> repo;
    private final Supplier<E> factory;
    private final TransactionTemplate tx;

    public JpaPinSessionStore(BasePinSessionRepository<E> repo, Supplier<E> factory,
                              PlatformTransactionManager txManager) {
        this.repo = repo;
        this.factory = factory;
        this.tx = new TransactionTemplate(txManager);
    }

    @Override
    public void create(PinSession session) {
        E e = factory.get();
        e.setSidHash(session.getSidHash());
        e.setTelegramId(session.getTelegramId());
        e.setCreatedAt(toDb(session.getCreatedAt()));
        e.setDeviceHash(session.getDeviceHash());
        e.setRevokedAt(toDb(session.getRevokedAt()));
        e.markNew(); // insert, never merge over an existing session
        tx.executeWithoutResult(st -> repo.saveAndFlush(e));
    }

    @Override
    public Optional<PinSession> find(String sidHash) {
        return repo.findById(sidHash).map(JpaPinSessionStore::toSession);
    }

    @Override
    public <T> Optional<T> update(String sidHash, Function<PinSession, T> change) {
        return tx.execute(st -> {
            E e = repo.findForUpdate(sidHash).orElse(null);
            if (e == null) return Optional.<T>empty();
            PinSession s = toSession(e);
            T out = change.apply(s);
            e.setDeviceHash(s.getDeviceHash());
            e.setRevokedAt(toDb(s.getRevokedAt()));
            repo.saveAndFlush(e);
            return Optional.ofNullable(out);
        });
    }

    @Override
    public int revokeAll(long telegramId, String keepSidHash, Instant at) {
        return repo.revokeAll(telegramId, keepSidHash, toDb(at));
    }

    @Override
    public int purge(Instant createdBefore, Instant revokedBefore) {
        return repo.purge(toDb(createdBefore), toDb(revokedBefore));
    }

    private static PinSession toSession(BasePinSession e) {
        PinSession s = new PinSession(e.getSidHash(), e.getTelegramId(), fromDb(e.getCreatedAt()));
        s.setDeviceHash(e.getDeviceHash());
        s.setRevokedAt(fromDb(e.getRevokedAt()));
        return s;
    }
}
