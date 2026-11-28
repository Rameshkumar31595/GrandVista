package com.grandvista.bookingservice.service;

import com.grandvista.bookingservice.entity.BookingStatus;
import com.grandvista.bookingservice.entity.UserDeletionGate;
import com.grandvista.bookingservice.exception.AccountClosingException;
import com.grandvista.bookingservice.repository.BookingRepository;
import com.grandvista.bookingservice.repository.UserDeletionGateRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;

/**
 * Booking-side half of deleting a user. The Auth Service calls {@link #closeIfNoOpenBookings} once; it is
 * idempotent, so a timed-out call can simply be repeated.
 * <p>
 * Correctness argument: bookings are created inside a transaction that first takes a shared lock on the user's gate
 * row ({@link #requireOpenForNewBooking}). Closing takes the exclusive lock, so it waits for every booking
 * creation already in flight, then counts (and sees them), and after the gate is closed every later creation is
 * refused. Paying, expiring and cancelling an existing booking never create a new open booking, so they need no gate.
 */
@Service
public class UserDeletionGateService {

    private static final Logger log = LoggerFactory.getLogger(UserDeletionGateService.class);
    static final List<BookingStatus> UNSETTLED = List.of(BookingStatus.PENDING, BookingStatus.PAYMENT_IN_PROGRESS,
            BookingStatus.CANCELLATION_PENDING);

    public enum Outcome { CLOSED, BLOCKED }

    public record Result(Outcome outcome, long openBookings) { }

    private final UserDeletionGateRepository gates;
    private final BookingRepository bookings;
    private final TransactionTemplate tx;
    private final TransactionTemplate newTx;
    private final Clock clock;

    public UserDeletionGateService(UserDeletionGateRepository gates, BookingRepository bookings,
                                   PlatformTransactionManager transactionManager, Clock clock) {
        this.gates = gates;
        this.bookings = bookings;
        this.tx = new TransactionTemplate(transactionManager);
        this.newTx = new TransactionTemplate(transactionManager);
        this.newTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.clock = clock;
    }

    /** Creates the user's gate row if missing (own transaction, so a lost insert race cannot poison the caller's). */
    public void ensureGate(Long userId) {
        if (gates.existsById(userId)) {
            return;
        }
        try {
            newTx.executeWithoutResult(status -> gates.saveAndFlush(new UserDeletionGate(userId)));
        } catch (DataIntegrityViolationException alreadyCreatedByAnotherRequest) {
            log.debug("Gate row for user id={} was created concurrently", userId);
        }
    }

    /** Call inside the transaction that inserts a booking for {@code userId}; call {@link #ensureGate} before it. */
    public void requireOpenForNewBooking(Long userId) {
        UserDeletionGate gate = gates.findForShare(userId).orElseThrow(
                () -> new IllegalStateException("Gate row missing for user " + userId));
        if (gate.isClosed()) {
            throw new AccountClosingException(userId);
        }
    }

    public Result closeIfNoOpenBookings(Long userId) {
        ensureGate(userId);
        return tx.execute(status -> {
            UserDeletionGate gate = gates.findForUpdate(userId).orElseThrow(
                    () -> new IllegalStateException("Gate row missing for user " + userId));
            if (gate.isClosed()) {
                return new Result(Outcome.CLOSED, 0);
            }
            // One day of slack: a stay checking out "today" in any timezone still counts as upcoming.
            long open = bookings.countOpenForUser(userId, UNSETTLED, BookingStatus.CONFIRMED,
                    LocalDate.now(clock).minusDays(1));
            if (open > 0) {
                return new Result(Outcome.BLOCKED, open);
            }
            gate.close();
            log.info("Deletion gate closed for user id={}", userId);
            return new Result(Outcome.CLOSED, 0);
        });
    }
}
