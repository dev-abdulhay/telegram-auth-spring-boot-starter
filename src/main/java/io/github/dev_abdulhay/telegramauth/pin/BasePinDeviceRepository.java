package io.github.dev_abdulhay.telegramauth.pin;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.NoRepositoryBean;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

/** Base repository for any {@link BasePinDevice} subtype. */
@NoRepositoryBean
public interface BasePinDeviceRepository<E extends BasePinDevice> extends JpaRepository<E, String> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from #{#entityName} e where e.id = :id")
    Optional<E> findForUpdate(@Param("id") String id);

    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("update #{#entityName} e set e.unlockedAt = null where e.telegramId = :telegramId")
    int closeAllWindows(@Param("telegramId") Long telegramId);
}
