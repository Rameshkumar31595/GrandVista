package com.grandvista.bookingservice.notification;

import com.grandvista.bookingservice.dto.BookingResponse;
import com.grandvista.bookingservice.entity.Booking;
import com.grandvista.bookingservice.repository.BookingRepository;
import org.junit.jupiter.api.BeforeEach;
import org.mockito.ArgumentCaptor;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mail.MailSendException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class BookingConfirmationNotifierTest {

    /** Clock the test can move forward. */
    static class MutableClock extends Clock {
        Instant now = Instant.parse("2030-01-01T10:00:00Z");
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    private BookingRepository repo;
    private JavaMailSender sender;
    private MutableClock clock;
    private Booking booking;

    @BeforeEach
    void setUp() {
        repo = mock(BookingRepository.class);
        sender = mock(JavaMailSender.class);
        clock = new MutableClock();
        booking = confirmedBooking("guest@example.com");
        when(repo.findByIdForUpdate(42L)).thenReturn(Optional.of(booking));
    }

    private static Booking confirmedBooking(String email) {
        Booking b = new Booking(5L, 10L, 3L, "Taj Test", "A-101", "DELUXE", LocalDate.of(2030, 9, 20),
                LocalDate.of(2030, 9, 23), 2, new BigDecimal("4500.00"), 300L, Instant.parse("2030-01-01T11:00:00Z"));
        b.setGuestContact(email, "Asha");
        b.beginPayment();
        b.confirm(7L, "TXN-123");
        ReflectionTestUtils.setField(b, "id", 42L);
        ReflectionTestUtils.setField(b, "createdAt", Instant.parse("2030-01-01T09:00:00Z"));
        return b;
    }

    @SuppressWarnings("unchecked")
    private BookingConfirmationNotifier notifier(boolean enabled, String from, JavaMailSender mailSender) {
        ObjectProvider<JavaMailSender> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(mailSender);
        return new BookingConfirmationNotifier(repo, provider, new TransactionTemplate(mock(PlatformTransactionManager.class)),
                clock, enabled, from, 3, Duration.ofMinutes(2));
    }

    @Test
    void messageContainsBookingDetails() {
        SimpleMailMessage m = BookingConfirmationNotifier.buildMessage(BookingResponse.from(booking),
                "guest@example.com", "Asha", "no-reply@example.com");
        assertThat(m.getTo()).containsExactly("guest@example.com");
        assertThat(m.getSubject()).isEqualTo("GrandVista booking #42 confirmed");
        assertThat(m.getText()).contains("simulated", "no real money was charged", "Hello Asha", "Taj Test", "A-101", "2030-09-20", "3 night(s)",
                "INR 4500.00", "TXN-123");
    }

    @Test
    void sendsOnceAndNeverTwice() {
        BookingConfirmationNotifier n = notifier(true, "no-reply@example.com", sender);
        n.process(42L);
        n.process(42L);
        n.process(42L);
        verify(sender, times(1)).send(any(SimpleMailMessage.class));
        assertThat(booking.getConfirmationEmailSentAt()).isNotNull();
        assertThat(BookingResponse.from(booking).confirmationEmailSentAt()).isEqualTo(clock.now);
    }

    @Test
    void failedSendIsRetriedAfterDelayAndThenSentOnce() {
        doThrow(new MailSendException("smtp down")).doNothing().when(sender).send(any(SimpleMailMessage.class));
        BookingConfirmationNotifier n = notifier(true, "no-reply@example.com", sender);

        n.process(42L);                                   // attempt 1 fails
        assertThat(booking.getConfirmationEmailSentAt()).isNull();
        assertThat(booking.getConfirmationEmailAttempts()).isEqualTo(1);

        n.process(42L);                                   // too soon: no second attempt
        verify(sender, times(1)).send(any(SimpleMailMessage.class));

        clock.now = clock.now.plus(Duration.ofMinutes(3));
        n.process(42L);                                   // attempt 2 succeeds
        verify(sender, times(2)).send(any(SimpleMailMessage.class));
        assertThat(booking.getConfirmationEmailSentAt()).isNotNull();

        clock.now = clock.now.plus(Duration.ofHours(1));
        n.process(42L);                                   // already sent
        verify(sender, times(2)).send(any(SimpleMailMessage.class));
    }

    @Test
    void givesUpAfterMaxAttemptsAndBookingStaysConfirmed() {
        doThrow(new MailSendException("smtp down")).when(sender).send(any(SimpleMailMessage.class));
        BookingConfirmationNotifier n = notifier(true, "no-reply@example.com", sender);
        for (int i = 0; i < 6; i++) {
            n.process(42L);
            clock.now = clock.now.plus(Duration.ofMinutes(3));
        }
        verify(sender, times(3)).send(any(SimpleMailMessage.class));
        assertThat(booking.getConfirmationEmailAttempts()).isEqualTo(3);
        assertThat(booking.getStatus().name()).isEqualTo("CONFIRMED");
    }

    @Test
    void cancelledBookingGetsNoEmail() {
        booking.requireCancellation("Room could not be confirmed");
        notifier(true, "no-reply@example.com", sender).process(42L);
        verifyNoInteractions(sender);
    }

    @Test
    void bookingWithoutGuestEmailIsSkipped() {
        Booking noEmail = confirmedBooking(null);
        when(repo.findByIdForUpdate(42L)).thenReturn(Optional.of(noEmail));
        notifier(true, "no-reply@example.com", sender).process(42L);
        verifyNoInteractions(sender);
    }

    @Test
    void invalidAddressIsNotStored() {
        Booking b = confirmedBooking("bad address@x.com\r\nBcc: evil@x.com");
        assertThat(b.getGuestEmail()).isNull();
    }

    @Test
    void disabledOrUnconfiguredDoesNothingAndClaimsNothing() {
        notifier(false, "no-reply@example.com", sender).process(42L);
        notifier(true, "", sender).process(42L);
        notifier(true, "no-reply@example.com", null).process(42L);
        verifyNoInteractions(sender);
        assertThat(booking.getConfirmationEmailAttempts()).isZero();
    }

    @Test
    void sweepPicksUpRecoveryConfirmedBookings() {
        when(repo.findConfirmationEmailCandidates(any(), eq(3), any())).thenReturn(List.of(42L));
        notifier(true, "no-reply@example.com", sender).sweep();
        verify(sender, times(1)).send(any(SimpleMailMessage.class));
    }

    @Test
    void sweepDisabledDoesNotQuery() {
        notifier(false, "no-reply@example.com", sender).sweep();
        verify(repo, never()).findConfirmationEmailCandidates(any(), anyInt(), any());
    }

    @Test
    void repositoryFailureNeverEscapes() {
        when(repo.findConfirmationEmailCandidates(any(), anyInt(), any())).thenThrow(new RuntimeException("db down"));
        notifier(true, "no-reply@example.com", sender).sweep();
        when(repo.findByIdForUpdate(42L)).thenThrow(new RuntimeException("db down"));
        notifier(true, "no-reply@example.com", sender).process(42L);
    }

    // ---------------------------------------------------------------- cancellation email

    private Booking cancelledAfterConfirmationEmail() {
        booking.markConfirmationEmailSent(clock.now);
        booking.requireCancellation("Cancelled by guest");
        booking.completeCancellation();
        return booking;
    }

    @Test
    void cancellationMessageContainsDetailsAndRefund() {
        cancelledAfterConfirmationEmail();
        SimpleMailMessage m = BookingConfirmationNotifier.buildCancellationMessage(BookingResponse.from(booking),
                "guest@example.com", "Asha", "no-reply@example.com", BookingConfirmationNotifier.CancellationKind.REFUNDED);
        assertThat(m.getTo()).containsExactly("guest@example.com");
        assertThat(m.getSubject()).isEqualTo("GrandVista booking #42 cancelled");
        assertThat(m.getText()).contains("Hello Asha", "has been cancelled", "INR 4500.00", "simulated payment", "marked as refunded", "no real money", "Taj Test",
                "TXN-123");
    }

    @Test
    void cancellationSentOnceAfterConfirmationWasSent() {
        cancelledAfterConfirmationEmail();
        BookingConfirmationNotifier n = notifier(true, "no-reply@example.com", sender);
        n.processCancellation(42L);
        n.processCancellation(42L);
        verify(sender, times(1)).send(any(SimpleMailMessage.class));
        assertThat(booking.getCancellationEmailSentAt()).isNotNull();
    }

    @Test
    void cancellationIsSentEvenIfTheConfirmationEmailNeverWentOut() {
        booking.requireCancellation("Cancelled by guest");
        booking.completeCancellation();                       // confirmation email was never sent
        notifier(true, "no-reply@example.com", sender).processCancellation(42L);
        verify(sender, times(1)).send(any(SimpleMailMessage.class));
    }

    @Test
    void unpaidCancellationSaysNoPaymentWasTakenAndHasNoRefundLine() {
        Booking unpaid = new Booking(5L, 10L, 3L, "Taj Test", "A-101", "DELUXE", LocalDate.of(2030, 9, 20),
                LocalDate.of(2030, 9, 23), 2, new BigDecimal("4500.00"), 300L, Instant.parse("2030-01-01T11:00:00Z"));
        unpaid.setGuestContact("guest@example.com", "Asha");
        unpaid.cancel("Payment window expired - the room was released");
        ReflectionTestUtils.setField(unpaid, "id", 42L);
        assertThat(unpaid.wasRefunded()).isFalse();
        SimpleMailMessage m = BookingConfirmationNotifier.buildCancellationMessage(BookingResponse.from(unpaid),
                "guest@example.com", "Asha", "no-reply@example.com", BookingConfirmationNotifier.CancellationKind.NO_PAYMENT);
        assertThat(m.getText()).contains("No payment was taken").doesNotContain("refunded", "Payment reference");
    }

    @Test
    void paidCancellationWithFailedOrIncompleteRefundSendsNothingYet() {
        // refund call failed: the service leaves the booking in CANCELLATION_PENDING and retries, it is never CANCELLED
        booking.requireCancellation("Cancelled by guest");
        assertThat(booking.getStatus().name()).isEqualTo("CANCELLATION_PENDING");
        notifier(true, "no-reply@example.com", sender).processCancellation(42L);
        verifyNoInteractions(sender);
        assertThat(booking.getCancellationEmailAttempts()).isZero();
    }

    @Test
    void cancelledBookingWithAPaymentButNoRecordedRefundNeverSaysRefunded() {
        booking.cancel("Payment failed");                      // CANCELLED, paymentId present, no refund recorded
        assertThat(booking.wasRefunded()).isFalse();
        notifier(true, "no-reply@example.com", sender).processCancellation(42L);
        ArgumentCaptor<SimpleMailMessage> sent = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(sender).send(sent.capture());
        assertThat(sent.getValue().getText()).contains("No refund was issued", "Payment reference")
                .doesNotContain("has been refunded", "No payment was taken");
    }

    @Test
    void noCancellationEmailWhileCancellationIsStillPending() {
        booking.requireCancellation("Cancelled by guest");   // refund not done yet: status CANCELLATION_PENDING
        notifier(true, "no-reply@example.com", sender).processCancellation(42L);
        verifyNoInteractions(sender);
    }

    @Test
    void cancellationRetriesThenGivesUp() {
        cancelledAfterConfirmationEmail();
        doThrow(new MailSendException("smtp down")).when(sender).send(any(SimpleMailMessage.class));
        BookingConfirmationNotifier n = notifier(true, "no-reply@example.com", sender);
        for (int i = 0; i < 6; i++) {
            n.processCancellation(42L);
            clock.now = clock.now.plus(Duration.ofMinutes(3));
        }
        verify(sender, times(3)).send(any(SimpleMailMessage.class));
        assertThat(booking.getCancellationEmailAttempts()).isEqualTo(3);
        assertThat(booking.getStatus().name()).isEqualTo("CANCELLED");
    }

    @Test
    void cancellationDisabledDoesNothing() {
        cancelledAfterConfirmationEmail();
        notifier(false, "no-reply@example.com", sender).processCancellation(42L);
        notifier(false, "no-reply@example.com", sender).triggerCancellationFor(42L);
        verifyNoInteractions(sender);
    }

    @Test
    void sweepAlsoPicksUpCancelledBookings() {
        cancelledAfterConfirmationEmail();
        when(repo.findCancellationEmailCandidates(any(), eq(3), any())).thenReturn(List.of(42L));
        notifier(true, "no-reply@example.com", sender).sweep();
        verify(sender, times(1)).send(any(SimpleMailMessage.class));
    }
}
