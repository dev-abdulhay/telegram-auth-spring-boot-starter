package io.github.dev_abdulhay.telegramauth.pin;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;

import static io.github.dev_abdulhay.telegramauth.pin.PinTimes.fromDb;
import static io.github.dev_abdulhay.telegramauth.pin.PinTimes.toDb;

/**
 * {@link PinStore} on JPA. {@link #update} locks the row ({@code SELECT ... FOR UPDATE})
 * for the whole read-modify-write, so concurrent wrong PINs are all counted. A first
 * write racing another one for the same person is retried once against the row the
 * other one inserted.
 */
public class JpaPinStore<E extends BasePinUser> implements PinStore {

    private final BasePinUserRepository<E> repo;
    private final Supplier<E> factory;
    private final TransactionTemplate tx;

    /** @param factory makes a blank, unsaved entity, e.g. {@code PinUser::new} */
    public JpaPinStore(BasePinUserRepository<E> repo, Supplier<E> factory, PlatformTransactionManager txManager) {
        this.repo = repo;
        this.factory = factory;
        this.tx = new TransactionTemplate(txManager);
    }

    @Override
    public Optional<PinRecord> find(long telegramId) {
        return repo.findById(telegramId).map(JpaPinStore::toRecord);
    }

    @Override
    public <T> T update(long telegramId, Function<PinRecord, T> change) {
        try {
            return tx.execute(st -> apply(telegramId, change));
        } catch (DataIntegrityViolationException firstInsertRace) {
            return tx.execute(st -> apply(telegramId, change));
        }
    }

    private <T> T apply(long telegramId, Function<PinRecord, T> change) {
        E entity = repo.findForUpdate(telegramId).orElse(null);
        PinRecord record;
        if (entity == null) {
            entity = factory.get();
            entity.setTelegramId(telegramId);
            entity.markNew();
            record = new PinRecord(telegramId);
        } else {
            record = toRecord(entity);
        }
        T out = change.apply(record);
        copy(record, entity);
        repo.saveAndFlush(entity);
        return out;
    }

    static PinRecord toRecord(BasePinUser e) {
        PinRecord r = new PinRecord(e.getTelegramId());
        r.setPinHash(e.getPinHash());
        r.setPinSetAt(fromDb(e.getPinSetAt()));
        r.setFailedAttempts(e.getFailedAttempts());
        r.setLockedUntil(fromDb(e.getLockedUntil()));
        r.setLockedPermanently(e.isLockedPermanently());
        r.setUnlockCodeHash(e.getUnlockCodeHash());
        r.setUnlockCodeExpiresAt(fromDb(e.getUnlockCodeExpiresAt()));
        r.setUnlockCodeAttempts(e.getUnlockCodeAttempts());
        r.setUnlockCodeIssuedBy(e.getUnlockCodeIssuedBy());
        return r;
    }

    private static void copy(PinRecord r, BasePinUser e) {
        e.setPinHash(r.getPinHash());
        e.setPinSetAt(toDb(r.getPinSetAt()));
        e.setFailedAttempts(r.getFailedAttempts());
        e.setLockedUntil(toDb(r.getLockedUntil()));
        e.setLockedPermanently(r.isLockedPermanently());
        e.setUnlockCodeHash(r.getUnlockCodeHash());
        e.setUnlockCodeExpiresAt(toDb(r.getUnlockCodeExpiresAt()));
        e.setUnlockCodeAttempts(r.getUnlockCodeAttempts());
        e.setUnlockCodeIssuedBy(r.getUnlockCodeIssuedBy());
    }
}
