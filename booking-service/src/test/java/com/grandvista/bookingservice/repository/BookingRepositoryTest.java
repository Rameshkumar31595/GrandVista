package com.grandvista.bookingservice.repository;

import com.grandvista.bookingservice.entity.Booking;
import com.grandvista.bookingservice.entity.BookingStatus;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest
class BookingRepositoryTest {

    @Autowired
    private BookingRepository bookingRepository;
    @Autowired
    private TestEntityManager entityManager;

    @Test
    void onlyPendingBookingsWithLapsedPaymentWindowAreCancelled() {
        Instant now = Instant.now();
        Booking lapsed = bookingRepository.save(booking(now.minusSeconds(60)));
        Booking stillOpen = bookingRepository.save(booking(now.plusSeconds(600)));
        Booking confirmed = booking(now.minusSeconds(60));
        confirmed.confirm(1L, "GV-PAY-1");
        confirmed = bookingRepository.save(confirmed);
        entityManager.flush();

        int cancelled = bookingRepository.cancelExpiredPendingBookings(now, BookingStatus.PENDING,
                BookingStatus.CANCELLED, "Payment not completed in time");
        entityManager.clear();

        assertThat(cancelled).isEqualTo(1);
        assertThat(bookingRepository.findById(lapsed.getId())).get()
                .extracting(Booking::getStatus).isEqualTo(BookingStatus.CANCELLED);
        assertThat(bookingRepository.findById(stillOpen.getId())).get()
                .extracting(Booking::getStatus).isEqualTo(BookingStatus.PENDING);
        assertThat(bookingRepository.findById(confirmed.getId())).get()
                .extracting(Booking::getStatus).isEqualTo(BookingStatus.CONFIRMED);
    }

    @Test
    void bookingsAreListedPerUser() {
        bookingRepository.save(booking(Instant.now().plusSeconds(600)));

        assertThat(bookingRepository.findByUserIdOrderByCreatedAtDesc(5L)).hasSize(1);
        assertThat(bookingRepository.findByUserIdOrderByCreatedAtDesc(6L)).isEmpty();
    }

    @Test
    void confirmationEmailCandidatesAreRecentConfirmedUnsentWithAddressAndAttemptsLeft() {
        Booking due = confirmedWithEmail("a@example.com");
        Booking sent = confirmedWithEmail("b@example.com");
        sent.markConfirmationEmailSent(Instant.now());
        Booking noEmail = confirmedWithEmail(null);
        Booking pending = booking(Instant.now().plusSeconds(600));
        pending.setGuestContact("c@example.com", "C");
        Booking exhausted = confirmedWithEmail("d@example.com");
        for (int i = 0; i < 3; i++) {
            exhausted.claimConfirmationEmail(Instant.now().plusSeconds(1000L * (i + 1)), 3,
                    java.time.Duration.ofMinutes(2));
        }
        List<Booking> all = List.of(due, sent, noEmail, pending, exhausted);
        all.forEach(bookingRepository::save);
        entityManager.flush();

        List<Long> ids = bookingRepository.findConfirmationEmailCandidates(BookingStatus.CONFIRMED, 3,
                Instant.now().minusSeconds(3600));
        assertThat(ids).containsExactly(due.getId());
        assertThat(bookingRepository.findConfirmationEmailCandidates(BookingStatus.CONFIRMED, 3,
                Instant.now().plusSeconds(3600))).isEmpty();
    }

    private static Booking confirmedWithEmail(String email) {
        Booking b = booking(Instant.now().plusSeconds(600));
        b.setGuestContact(email, "Guest");
        b.beginPayment();
        b.confirm(1L, "GV-PAY-1");
        return b;
    }

    private static Booking booking(Instant holdExpiresAt) {
        return new Booking(5L, 10L, 1L, "GrandVista Test", "203", "DELUXE", LocalDate.of(2030, 9, 20),
                LocalDate.of(2030, 9, 23), 2, new BigDecimal("15000.00"), 300L, holdExpiresAt);
    }
}
