package com.grandvista.bookingservice.repository;

import com.grandvista.bookingservice.entity.Booking;
import com.grandvista.bookingservice.entity.BookingStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface BookingRepository extends JpaRepository<Booking, Long> {

    List<Booking> findByUserIdOrderByCreatedAtDesc(Long userId);

    List<Booking> findAllByOrderByCreatedAtDesc();

    /**
     * Bookings that must block deleting the guest: unsettled ones (pending, payment in progress, cancellation
     * still refunding) and confirmed stays that have not finished yet.
     */
    @Query("""
            select count(b) from Booking b
            where b.userId = :userId
              and (b.status in :unsettled or (b.status = :confirmed and b.checkOut >= :earliestCheckOut))
            """)
    long countOpenForUser(@Param("userId") Long userId,
                          @Param("unsettled") java.util.Collection<BookingStatus> unsettled,
                          @Param("confirmed") BookingStatus confirmed,
                          @Param("earliestCheckOut") java.time.LocalDate earliestCheckOut);

    List<Booking> findByStatusOrderByCreatedAtDesc(BookingStatus status);

    /** Bookings parked in an intermediate state that nobody has touched since {@code cutoff} (recovery job). */
    List<Booking> findByStatusAndUpdatedAtBefore(BookingStatus status, Instant cutoff);

    /** Locks the booking row so that a double-clicked "Pay" cannot charge the same booking twice. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select b from Booking b where b.id = :id")
    Optional<Booking> findByIdForUpdate(@Param("id") Long id);

    /** Unpaid bookings whose room hold has lapsed are cancelled (the Room Service already stopped blocking them). */
    @Modifying
    @Query("""
            update Booking b
               set b.status = :cancelled, b.statusReason = :reason, b.holdExpiresAt = null,
                   b.updatedAt = :now, b.version = b.version + 1
             where b.status = :pending and b.holdExpiresAt <= :now
            """)
    int cancelExpiredPendingBookings(@Param("now") Instant now,
                                     @Param("pending") BookingStatus pending,
                                     @Param("cancelled") BookingStatus cancelled,
                                     @Param("reason") String reason);

    /** Ids of recently confirmed bookings whose confirmation email is still to be sent (sweep + recovery). */
    @Query("""
            select b.id from Booking b
             where b.status = :status and b.confirmationEmailSentAt is null and b.guestEmail is not null
               and coalesce(b.confirmationEmailAttempts, 0) < :maxAttempts and b.createdAt >= :since
             order by b.id
            """)
    List<Long> findConfirmationEmailCandidates(@Param("status") BookingStatus status,
                                               @Param("maxAttempts") int maxAttempts,
                                               @Param("since") Instant since);

    /** Ids of recently cancelled bookings (paid or unpaid) whose guest still has to be told. */
    @Query("""
            select b.id from Booking b
             where b.status = :status and b.cancellationEmailSentAt is null
               and b.guestEmail is not null and coalesce(b.cancellationEmailAttempts, 0) < :maxAttempts
               and b.updatedAt >= :since
             order by b.id
            """)
    List<Long> findCancellationEmailCandidates(@Param("status") BookingStatus status,
                                               @Param("maxAttempts") int maxAttempts,
                                               @Param("since") Instant since);
}
