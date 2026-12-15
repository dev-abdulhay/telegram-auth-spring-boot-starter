package io.github.dev_abdulhay.telegramauth.pin;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.repository.NoRepositoryBean;

import java.time.OffsetDateTime;
import java.util.List;

/** Base repository for any {@link BasePinAuditEntry} subtype. */
@NoRepositoryBean
public interface BasePinAuditEntryRepository<E extends BasePinAuditEntry> extends JpaRepository<E, String> {

    List<E> findByTargetTelegramIdAndAtGreaterThanEqualOrderByAtDesc(Long targetTelegramId, OffsetDateTime since);

    List<E> findByActorTelegramIdAndAtGreaterThanEqualOrderByAtDesc(Long actorTelegramId, OffsetDateTime since);
}
