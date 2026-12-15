package io.github.dev_abdulhay.telegramauth.pin;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.NoRepositoryBean;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

/** Base repository for any {@link BasePinUser} subtype. */
@NoRepositoryBean
public interface BasePinUserRepository<E extends BasePinUser> extends JpaRepository<E, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from #{#entityName} e where e.telegramId = :id")
    Optional<E> findForUpdate(@Param("id") Long telegramId);
}
