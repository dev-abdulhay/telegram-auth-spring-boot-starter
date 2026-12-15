package io.github.dev_abdulhay.telegramauth.pin;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.NoRepositoryBean;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.Optional;

/** Base repository for any {@link BasePinSession} subtype. */
@NoRepositoryBean
public interface BasePinSessionRepository<E extends BasePinSession> extends JpaRepository<E, String> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from #{#entityName} e where e.sidHash = :sidHash")
    Optional<E> findForUpdate(@Param("sidHash") String sidHash);

    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("update #{#entityName} e set e.revokedAt = :at where e.telegramId = :telegramId "
            + "and e.revokedAt is null and (:keep is null or e.sidHash <> :keep)")
    int revokeAll(@Param("telegramId") Long telegramId, @Param("keep") String keepSidHash,
                  @Param("at") OffsetDateTime at);

    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("delete from #{#entityName} e where e.createdAt < :createdBefore "
            + "or (e.revokedAt is not null and e.revokedAt < :revokedBefore)")
    int purge(@Param("createdBefore") OffsetDateTime createdBefore,
              @Param("revokedBefore") OffsetDateTime revokedBefore);
}
