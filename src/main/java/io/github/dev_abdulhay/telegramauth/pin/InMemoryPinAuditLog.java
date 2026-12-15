package io.github.dev_abdulhay.telegramauth.pin;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Predicate;

/** Default {@link PinAuditLog}: one instance only, lost on restart. */
public final class InMemoryPinAuditLog implements PinAuditLog {

    private final List<PinAuditEntry> entries = new ArrayList<>();

    @Override
    public synchronized void append(PinAuditEntry entry) {
        entries.add(entry);
    }

    @Override
    public List<PinAuditEntry> findByTarget(long targetTelegramId, Instant since) {
        return select(e -> e.targetTelegramId() == targetTelegramId && !e.at().isBefore(since));
    }

    @Override
    public List<PinAuditEntry> findByActor(long actorTelegramId, Instant since) {
        return select(e -> e.actorTelegramId() == actorTelegramId && !e.at().isBefore(since));
    }

    private synchronized List<PinAuditEntry> select(Predicate<PinAuditEntry> p) {
        List<PinAuditEntry> out = new ArrayList<>(entries.stream().filter(p).toList());
        out.sort(Comparator.comparing(PinAuditEntry::at).reversed());
        return out;
    }
}
