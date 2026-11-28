package com.grandvista.bookingservice.repository;

import com.grandvista.bookingservice.entity.UserDeletionGate;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface UserDeletionGateRepository extends JpaRepository<UserDeletionGate, Long> {

    /** Shared lock: bookings for the same user may be created concurrently, but not while the gate is being closed. */
    @Lock(LockModeType.PESSIMISTIC_READ)
    @Query("select g from UserDeletionGate g where g.userId = :userId")
    Optional<UserDeletionGate> findForShare(@Param("userId") Long userId);

    /** Exclusive lock: waits for every in-flight booking creation of this user to commit first. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select g from UserDeletionGate g where g.userId = :userId")
    Optional<UserDeletionGate> findForUpdate(@Param("userId") Long userId);
}
