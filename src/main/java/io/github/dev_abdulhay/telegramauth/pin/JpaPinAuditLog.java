package io.github.dev_abdulhay.telegramauth.pin;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

import static io.github.dev_abdulhay.telegramauth.pin.PinTimes.fromDb;
import static io.github.dev_abdulhay.telegramauth.pin.PinTimes.toDb;

/** {@link PinAuditLog} on JPA. */
public class JpaPinAuditLog<E extends BasePinAuditEntry> implements PinAuditLog {

    private final BasePinAuditEntryRepository<E> repo;
    private final Supplier<E> factory;

    public JpaPinAuditLog(BasePinAuditEntryRepository<E> repo, Supplier<E> factory) {
        this.repo = repo;
        this.factory = factory;
    }

    @Override
    public void append(PinAuditEntry entry) {
        E e = factory.get();
        e.setId(UUID.randomUUID().toString());
        e.setType(entry.type());
        e.setActorTelegramId(entry.actorTelegramId());
        e.setTargetTelegramId(entry.targetTelegramId());
        e.setAt(toDb(entry.at()));
        e.setDetail(entry.detail());
        repo.save(e);
    }

    @Override
    public List<PinAuditEntry> findByTarget(long targetTelegramId, Instant since) {
        return repo.findByTargetTelegramIdAndAtGreaterThanEqualOrderByAtDesc(targetTelegramId, toDb(since))
                .stream().map(JpaPinAuditLog::toEntry).toList();
    }

    @Override
    public List<PinAuditEntry> findByActor(long actorTelegramId, Instant since) {
        return repo.findByActorTelegramIdAndAtGreaterThanEqualOrderByAtDesc(actorTelegramId, toDb(since))
                .stream().map(JpaPinAuditLog::toEntry).toList();
    }

    private static PinAuditEntry toEntry(BasePinAuditEntry e) {
        return new PinAuditEntry(e.getType(), e.getActorTelegramId(), e.getTargetTelegramId(), fromDb(e.getAt()),
                e.getDetail());
    }
}
