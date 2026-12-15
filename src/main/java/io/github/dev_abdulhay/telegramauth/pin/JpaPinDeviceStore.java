package io.github.dev_abdulhay.telegramauth.pin;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;

import static io.github.dev_abdulhay.telegramauth.pin.PinTimes.fromDb;
import static io.github.dev_abdulhay.telegramauth.pin.PinTimes.toDb;

/** {@link PinDeviceStore} on JPA; locking as in {@link JpaPinStore}. */
public class JpaPinDeviceStore<E extends BasePinDevice> implements PinDeviceStore {

    private final BasePinDeviceRepository<E> repo;
    private final Supplier<E> factory;
    private final TransactionTemplate tx;

    public JpaPinDeviceStore(BasePinDeviceRepository<E> repo, Supplier<E> factory,
                             PlatformTransactionManager txManager) {
        this.repo = repo;
        this.factory = factory;
        this.tx = new TransactionTemplate(txManager);
    }

    @Override
    public Optional<PinDevice> find(long telegramId, String deviceHash) {
        return repo.findById(key(telegramId, deviceHash)).map(JpaPinDeviceStore::toDevice);
    }

    @Override
    public <T> T update(long telegramId, String deviceHash, Function<PinDevice, T> change) {
        try {
            return tx.execute(st -> apply(telegramId, deviceHash, change));
        } catch (DataIntegrityViolationException firstInsertRace) {
            return tx.execute(st -> apply(telegramId, deviceHash, change));
        }
    }

    @Override
    public void closeAllWindows(long telegramId) {
        repo.closeAllWindows(telegramId);
    }

    private <T> T apply(long telegramId, String deviceHash, Function<PinDevice, T> change) {
        String key = key(telegramId, deviceHash);
        E entity = repo.findForUpdate(key).orElse(null);
        PinDevice device;
        if (entity == null) {
            entity = factory.get();
            entity.setId(key);
            entity.setTelegramId(telegramId);
            entity.setDeviceHash(deviceHash);
            entity.markNew();
            device = new PinDevice(telegramId, deviceHash);
        } else {
            device = toDevice(entity);
        }
        T out = change.apply(device);
        entity.setFirstSeenAt(toDb(device.getFirstSeenAt()));
        entity.setTrustedAt(toDb(device.getTrustedAt()));
        entity.setUnlockedAt(toDb(device.getUnlockedAt()));
        entity.setLastActiveAt(toDb(device.getLastActiveAt()));
        repo.saveAndFlush(entity);
        return out;
    }

    private static String key(long telegramId, String deviceHash) {
        return telegramId + ":" + deviceHash;
    }

    private static PinDevice toDevice(BasePinDevice e) {
        PinDevice d = new PinDevice(e.getTelegramId(), e.getDeviceHash());
        d.setFirstSeenAt(fromDb(e.getFirstSeenAt()));
        d.setTrustedAt(fromDb(e.getTrustedAt()));
        d.setUnlockedAt(fromDb(e.getUnlockedAt()));
        d.setLastActiveAt(fromDb(e.getLastActiveAt()));
        return d;
    }
}
