package com.grandvista.bookingservice.notification;

import com.grandvista.bookingservice.entity.Booking;
import com.grandvista.bookingservice.repository.BookingRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Real repository, real JPQL queries, real row locks on an in-memory H2 database, the real notifier, and a fake
 * mail sender. Shows the full path booking row -> sweep -> mail -> "sent" stored. No SMTP server involved.
 */
@DataJpaTest
class BookingEmailDatabaseIntegrationTest {

    @Autowired
    private BookingRepository repository;
    @Autowired
    private TestEntityManager entityManager;
    @Autowired
    private PlatformTransactionManager txManager;

    @SuppressWarnings("unchecked")
    private BookingConfirmationNotifier notifier(JavaMailSender sender) {
        ObjectProvider<JavaMailSender> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(sender);
        return new BookingConfirmationNotifier(repository, provider, new TransactionTemplate(txManager),
                Clock.systemUTC(), true, "sender@example.com", 3, Duration.ofMinutes(2));
    }

    private Booking newBooking(String email) {
        Booking b = new Booking(5L, 10L, 3L, "Taj Test", "A-101", "DELUXE", LocalDate.of(2031, 9, 20),
                LocalDate.of(2031, 9, 23), 2, new BigDecimal("4500.00"), 300L, Instant.now().plusSeconds(600));
        b.setGuestContact(email, "Asha");
        return b;
    }

    @Test
    void confirmedBookingIsMailedOnceThroughTheSweepAndThenCancellationToo() {
        JavaMailSender sender = mock(JavaMailSender.class);
        BookingConfirmationNotifier n = notifier(sender);

        Booking paid = newBooking("guest@example.com");
        paid.beginPayment();
        paid.confirm(7L, "TXN-1");
        paid = repository.saveAndFlush(paid);
        Booking noAddress = newBooking(null);
        noAddress.beginPayment();
        noAddress.confirm(8L, "TXN-2");
        repository.saveAndFlush(noAddress);
        Booking stillPending = repository.saveAndFlush(newBooking("pending@example.com"));

        n.sweep();
        n.sweep();                                            // second sweep must not resend
        ArgumentCaptor<SimpleMailMessage> sent = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(sender, times(1)).send(sent.capture());
        assertThat(sent.getValue().getTo()).containsExactly("guest@example.com");
        assertThat(sent.getValue().getSubject()).contains("confirmed");
        entityManager.clear();
        assertThat(repository.findById(paid.getId()).orElseThrow().getConfirmationEmailSentAt()).isNotNull();
        assertThat(repository.findById(stillPending.getId()).orElseThrow().getConfirmationEmailSentAt()).isNull();

        // the guest cancels: refund done -> CANCELLED -> one cancellation mail, to the same guest only
        Booking toCancel = repository.findById(paid.getId()).orElseThrow();
        toCancel.requireCancellation("Cancelled by guest");
        toCancel.completeCancellation();
        repository.saveAndFlush(toCancel);
        n.sweep();
        n.sweep();
        ArgumentCaptor<SimpleMailMessage> all = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(sender, times(2)).send(all.capture());
        SimpleMailMessage cancel = all.getAllValues().get(1);
        assertThat(cancel.getTo()).containsExactly("guest@example.com");
        assertThat(cancel.getSubject()).contains("cancelled");
        assertThat(cancel.getText()).contains("refunded");
    }

    @Test
    void unpaidCancelledBookingGetsTheNoPaymentWording() {
        JavaMailSender sender = mock(JavaMailSender.class);
        Booking unpaid = newBooking("guest@example.com");
        unpaid.cancel("Cancelled by guest before payment");
        repository.saveAndFlush(unpaid);

        notifier(sender).sweep();

        ArgumentCaptor<SimpleMailMessage> sent = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(sender, times(1)).send(sent.capture());
        assertThat(sent.getValue().getText()).contains("No payment was taken");
    }

    @Test
    void sendFailureLeavesBookingUnsentForARetryAndCountsTheAttempt() {
        JavaMailSender sender = mock(JavaMailSender.class);
        org.mockito.Mockito.doThrow(new org.springframework.mail.MailSendException("down"))
                .when(sender).send(any(SimpleMailMessage.class));
        Booking paid = newBooking("guest@example.com");
        paid.beginPayment();
        paid.confirm(7L, "TXN-1");
        paid = repository.saveAndFlush(paid);

        notifier(sender).sweep();
        entityManager.clear();

        Booking after = repository.findById(paid.getId()).orElseThrow();
        assertThat(after.getConfirmationEmailSentAt()).isNull();
        assertThat(after.getConfirmationEmailAttempts()).isEqualTo(1);
        assertThat(after.getStatus().name()).isEqualTo("CONFIRMED");
    }
}
