package com.grandvista.authservice.verification;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface PasswordResetRepository extends JpaRepository<PasswordReset, Long> {

    void deleteByEmail(String email);

    /** Row lock: concurrent attempts on the same address are serialised, so the limits cannot be raced. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from PasswordReset p where p.email = :email")
    Optional<PasswordReset> findByEmailForUpdate(@Param("email") String email);
}
