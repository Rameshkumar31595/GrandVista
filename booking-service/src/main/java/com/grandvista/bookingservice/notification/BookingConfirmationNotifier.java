package com.grandvista.bookingservice.notification;

import com.grandvista.bookingservice.dto.BookingResponse;
import com.grandvista.bookingservice.entity.Booking;
import com.grandvista.bookingservice.entity.BookingStatus;
import com.grandvista.bookingservice.repository.BookingRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Sends the "booking confirmed" email and, if a confirmed booking is later cancelled, the "booking cancelled" email.
 * <p>
 * Rules (the booking is never at risk from email):
 * <ul>
 *   <li>OFF unless grandvista.notifications.email.enabled=true, a sender address and an SMTP host are set.</li>
 *   <li>Nothing here runs inside a booking/payment transaction. Every failure is caught and logged.</li>
 *   <li>No duplicates: the send is claimed under the booking row lock (attempt counter + timestamp) and recorded
 *       as sent afterwards, so the pay request and the sweep can never both send it. A duplicate is only possible
 *       if the process dies in the milliseconds between the SMTP hand-off and saving "sent".</li>
 *   <li>Retries: a failed attempt is retried by the sweep every retry-delay (default 2 min), at most max-attempts
 *       times (default 3), then abandoned and logged. Only bookings created in the last 24 hours are considered,
 *       so switching the feature on never mails old bookings.</li>
 *   <li>Bookings confirmed by the background recovery job are covered by the same sweep.</li>
 * </ul>
 */
@Component
public class BookingConfirmationNotifier implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(BookingConfirmationNotifier.class);
    private static final Duration LOOKBACK = Duration.ofHours(24);

    private final BookingRepository bookingRepository;
    private final ObjectProvider<JavaMailSender> mailSender;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final boolean enabled;
    private final String from;
    private final int maxAttempts;
    private final Duration retryDelay;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "booking-email");
        thread.setDaemon(true);
        return thread;
    });

    public BookingConfirmationNotifier(BookingRepository bookingRepository,
                                       ObjectProvider<JavaMailSender> mailSender,
                                       TransactionTemplate transactionTemplate, Clock clock,
                                       @Value("${grandvista.notifications.email.enabled:false}") boolean enabled,
                                       @Value("${grandvista.notifications.email.from:}") String from,
                                       @Value("${grandvista.notifications.email.max-attempts:3}") int maxAttempts,
                                       @Value("${grandvista.notifications.email.retry-delay:PT2M}") Duration retryDelay) {
        this.bookingRepository = bookingRepository;
        this.mailSender = mailSender;
        this.tx = transactionTemplate;
        this.clock = clock;
        this.enabled = enabled;
        this.from = from;
        this.maxAttempts = maxAttempts;
        this.retryDelay = retryDelay;
    }

    /** Called right after a successful payment; returns immediately. */
    public void triggerFor(Long bookingId) {
        if (!enabled) {
            return;
        }
        try {
            executor.execute(() -> process(bookingId));
        } catch (RuntimeException ex) {
            log.warn("Booking id={}: could not queue confirmation email ({}); the sweep will retry", bookingId,
                    ex.getMessage());
        }
    }

    /** Called after a cancel request completes; returns immediately. */
    public void triggerCancellationFor(Long bookingId) {
        if (!enabled) {
            return;
        }
        try {
            executor.execute(() -> processCancellation(bookingId));
        } catch (RuntimeException ex) {
            log.warn("Booking id={}: could not queue cancellation email ({}); the sweep will retry", bookingId,
                    ex.getMessage());
        }
    }

    /** Safety net: sends emails for confirmed bookings that were missed or whose earlier attempt failed. */
    @Scheduled(fixedDelayString = "PT1M", initialDelayString = "PT90S")
    public void sweep() {
        if (!enabled) {
            return;
        }
        try {
            List<Long> ids = bookingRepository.findConfirmationEmailCandidates(BookingStatus.CONFIRMED, maxAttempts,
                    clock.instant().minus(LOOKBACK));
            ids.forEach(this::process);
        } catch (RuntimeException ex) {
            log.warn("Confirmation email sweep failed ({})", ex.getMessage());
        }
        try {
            List<Long> ids = bookingRepository.findCancellationEmailCandidates(BookingStatus.CANCELLED, maxAttempts,
                    clock.instant().minus(LOOKBACK));
            ids.forEach(this::processCancellation);
        } catch (RuntimeException ex) {
            log.warn("Cancellation email sweep failed ({})", ex.getMessage());
        }
    }

    /** Never throws. Synchronous so tests can call it directly. */
    public void process(Long bookingId) {
        try {
            if (!enabled) {
                return;
            }
            JavaMailSender sender = mailSender.getIfAvailable();
            if (sender == null || from == null || from.isBlank()) {
                log.warn("Booking id={}: confirmation email skipped - sender address or mail server not configured",
                        bookingId);
                return;
            }
            SimpleMailMessage message = tx.execute(status -> claim(bookingId));
            if (message == null) {
                return;
            }
            try {
                sender.send(message);
            } catch (RuntimeException ex) {
                log.warn("Booking id={}: confirmation email attempt failed ({}); will retry if attempts remain",
                        bookingId, ex.getMessage());
                return;
            }
            tx.executeWithoutResult(status -> bookingRepository.findByIdForUpdate(bookingId)
                    .ifPresent(b -> b.markConfirmationEmailSent(clock.instant())));
            log.info("Booking id={}: confirmation email sent", bookingId);
        } catch (RuntimeException ex) {
            log.warn("Booking id={}: confirmation email processing failed ({})", bookingId, ex.getMessage());
        }
    }

    /** Never throws. Same rules as {@link #process}: claim under lock, send, then record as sent. */
    public void processCancellation(Long bookingId) {
        try {
            if (!enabled) {
                return;
            }
            JavaMailSender sender = mailSender.getIfAvailable();
            if (sender == null || from == null || from.isBlank()) {
                log.warn("Booking id={}: cancellation email skipped - sender address or mail server not configured",
                        bookingId);
                return;
            }
            SimpleMailMessage message = tx.execute(status -> {
                Booking booking = bookingRepository.findByIdForUpdate(bookingId).orElse(null);
                if (booking == null || !booking.claimCancellationEmail(clock.instant(), maxAttempts, retryDelay)) {
                    return null;
                }
                return buildCancellationMessage(BookingResponse.from(booking), booking.getGuestEmail(),
                        booking.getGuestName(), from, CancellationKind.of(booking));
            });
            if (message == null) {
                return;
            }
            try {
                sender.send(message);
            } catch (RuntimeException ex) {
                log.warn("Booking id={}: cancellation email attempt failed ({}); will retry if attempts remain",
                        bookingId, ex.getMessage());
                return;
            }
            tx.executeWithoutResult(status -> bookingRepository.findByIdForUpdate(bookingId)
                    .ifPresent(b -> b.markCancellationEmailSent(clock.instant())));
            log.info("Booking id={}: cancellation email sent", bookingId);
        } catch (RuntimeException ex) {
            log.warn("Booking id={}: cancellation email processing failed ({})", bookingId, ex.getMessage());
        }
    }

    static SimpleMailMessage buildCancellationMessage(BookingResponse b, String toEmail, String guestName,
                                                      String from, CancellationKind kind) {
        SimpleMailMessage message = new SimpleMailMessage();
        if (from != null && !from.isBlank()) {
            message.setFrom(from);
        }
        message.setTo(toEmail);
        message.setSubject("GrandVista booking #" + b.bookingId() + " cancelled");
        String name = guestName == null || guestName.isBlank() ? "Guest" : guestName.trim();
        // The wording follows what the system actually recorded. "Refunded" is only said when the refund step finished.
        String headline = switch (kind) {
            case REFUNDED -> "Your booking has been cancelled and the simulated payment of %s %s has been marked as refunded. GrandVista is a demo project: no real money was charged or returned."
                    .formatted(b.currency(), b.totalAmount());
            case NO_PAYMENT -> "Your booking has been cancelled. No payment was taken for it.";
            case OTHER -> "Your booking has been cancelled. No refund was issued through this cancellation. "
                    + "GrandVista is a demo project with simulated payments, so no real money was charged.";
        };
        boolean showReference = kind != CancellationKind.NO_PAYMENT;
        message.setText("""
                Hello %s,

                %s

                Booking number: %d
                Hotel: %s
                Room: %s (%s)
                Check-in: %s
                Check-out: %s (%d night(s))
                Guests: %d
                %s
                We hope to welcome you to GrandVista another time.
                """.formatted(name, headline, b.bookingId(), b.hotelName(), b.roomNumber(), b.roomType(),
                b.checkIn(), b.checkOut(), b.nights(), b.numberOfGuests(),
                showReference ? "Payment reference: " + (b.paymentReference() == null ? "-" : b.paymentReference()) + "\n" : ""));
        return message;
    }

    private SimpleMailMessage claim(Long bookingId) {
        Booking booking = bookingRepository.findByIdForUpdate(bookingId).orElse(null);
        if (booking == null || !booking.claimConfirmationEmail(clock.instant(), maxAttempts, retryDelay)) {
            return null;
        }
        if (booking.getConfirmationEmailAttempts() >= maxAttempts) {
            log.info("Booking id={}: last confirmation email attempt ({} of {})", bookingId,
                    booking.getConfirmationEmailAttempts(), maxAttempts);
        }
        return buildMessage(BookingResponse.from(booking), booking.getGuestEmail(), booking.getGuestName(), from);
    }

    static SimpleMailMessage buildMessage(BookingResponse b, String toEmail, String guestName, String from) {
        SimpleMailMessage message = new SimpleMailMessage();
        if (from != null && !from.isBlank()) {
            message.setFrom(from);
        }
        message.setTo(toEmail);
        message.setSubject("GrandVista booking #" + b.bookingId() + " confirmed");
        String name = guestName == null || guestName.isBlank() ? "Guest" : guestName.trim();
        message.setText("""
                Hello %s,

                Your booking is confirmed.

                GrandVista is a demo project: the payment below was simulated and no real money was charged.

                Booking number: %d
                Hotel: %s
                Room: %s (%s)
                Check-in: %s
                Check-out: %s (%d night(s))
                Guests: %d
                Amount (simulated payment): %s %s
                Payment reference: %s

                Thank you for choosing GrandVista.
                """.formatted(name, b.bookingId(), b.hotelName(), b.roomNumber(), b.roomType(), b.checkIn(),
                b.checkOut(), b.nights(), b.numberOfGuests(), b.currency(), b.totalAmount(),
                b.paymentReference() == null ? "-" : b.paymentReference()));
        return message;
    }

    /** What to tell the guest about money, taken from the booking's recorded state, never assumed. */
    enum CancellationKind {
        REFUNDED, NO_PAYMENT, OTHER;

        static CancellationKind of(Booking booking) {
            if (booking.wasRefunded()) {
                return REFUNDED;
            }
            return booking.hasNoPayment() ? NO_PAYMENT : OTHER;
        }
    }

    @Override
    public void destroy() {
        executor.shutdown();
    }
}
