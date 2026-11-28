package com.grandvista.bookingservice.service;

import com.grandvista.bookingservice.entity.Booking;
import com.grandvista.bookingservice.entity.BookingStatus;
import com.grandvista.bookingservice.exception.AccountClosingException;
import com.grandvista.bookingservice.repository.BookingRepository;
import com.grandvista.bookingservice.repository.UserDeletionGateRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Real threads, real commits. Runs on in-memory H2 by default; set GV_PG_URL (and optionally GV_PG_USER/PASSWORD)
 * to run the very same scenarios against PostgreSQL, which is what production uses.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({UserDeletionGateService.class, UserDeletionGateConcurrencyTest.Config.class})
@TestPropertySource(properties = {
        "spring.datasource.url=${GV_PG_URL:jdbc:h2:mem:gate;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=20000}",
        "spring.datasource.username=${GV_PG_USER:sa}",
        "spring.datasource.password=${GV_PG_PASSWORD:}",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.jpa.open-in-view=false"})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class UserDeletionGateConcurrencyTest {

    static class Config {
        @Bean
        Clock clock() {
            return Clock.fixed(Instant.parse("2026-11-28T10:00:00Z"), ZoneOffset.UTC);
        }
    }

    private static final AtomicLong USERS = new AtomicLong(1000);

    @Autowired
    private UserDeletionGateService gates;
    @Autowired
    private BookingRepository bookings;
    @Autowired
    private UserDeletionGateRepository gateRepository;
    @Autowired
    private PlatformTransactionManager transactionManager;

    private final ExecutorService pool = Executors.newFixedThreadPool(8);

    @AfterEach
    void stop() {
        pool.shutdownNow();
    }

    private static Booking booking(long userId, LocalDate checkIn, LocalDate checkOut) {
        return new Booking(userId, 10L, 1L, "GrandVista Test", "203", "DELUXE", checkIn, checkOut, 2,
                new BigDecimal("15000.00"), 300L, Instant.parse("2026-11-28T10:15:00Z"));
    }

    private static Booking booking(long userId) {
        return booking(userId, LocalDate.of(2026, 12, 20), LocalDate.of(2026, 12, 23));
    }

    @Test
    void closeWaitsForABookingCreationInFlightAndThenSeesIt() throws Exception {
        long user = USERS.incrementAndGet();
        gates.ensureGate(user);
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        CountDownLatch lockHeld = new CountDownLatch(1);
        CountDownLatch mayInsert = new CountDownLatch(1);

        Future<?> creator = pool.submit(() -> tx.executeWithoutResult(status -> {
            gates.requireOpenForNewBooking(user);
            lockHeld.countDown();
            await(mayInsert);
            bookings.saveAndFlush(booking(user));
        }));
        assertThat(lockHeld.await(10, TimeUnit.SECONDS)).isTrue();

        Future<UserDeletionGateService.Result> closer = pool.submit(() -> gates.closeIfNoOpenBookings(user));
        Thread.sleep(1500);
        assertThat(closer.isDone()).as("close must wait for the creation in flight").isFalse();

        mayInsert.countDown();
        creator.get(20, TimeUnit.SECONDS);
        UserDeletionGateService.Result result = closer.get(20, TimeUnit.SECONDS);

        assertThat(result.outcome()).isEqualTo(UserDeletionGateService.Outcome.BLOCKED);
        assertThat(result.openBookings()).isEqualTo(1);
        assertThat(gateRepository.findById(user)).get().extracting("closed").isEqualTo(false);
    }

    @Test
    void creationStartedAfterTheCloseIsRefusedForGood() {
        long user = USERS.incrementAndGet();
        assertThat(gates.closeIfNoOpenBookings(user).outcome()).isEqualTo(UserDeletionGateService.Outcome.CLOSED);
        TransactionTemplate tx = new TransactionTemplate(transactionManager);

        assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
            gates.ensureGate(user);
            gates.requireOpenForNewBooking(user);
            bookings.save(booking(user));
        })).isInstanceOf(AccountClosingException.class);
        assertThat(bookings.countOpenForUser(user, UserDeletionGateService.UNSETTLED, BookingStatus.CONFIRMED,
                LocalDate.of(2026, 11, 27))).isZero();
    }

    @Test
    void creationWaitingBehindAnInProgressCloseIsRefusedWhenTheCloseCommits() throws Exception {
        long user = USERS.incrementAndGet();
        gates.ensureGate(user);
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        CountDownLatch lockHeld = new CountDownLatch(1);
        CountDownLatch mayCommit = new CountDownLatch(1);

        Future<?> closer = pool.submit(() -> tx.executeWithoutResult(status -> {
            gateRepository.findForUpdate(user).orElseThrow().close();
            gateRepository.flush();
            lockHeld.countDown();
            await(mayCommit);
        }));
        assertThat(lockHeld.await(10, TimeUnit.SECONDS)).isTrue();

        Future<?> creator = pool.submit(() -> tx.executeWithoutResult(status -> {
            gates.requireOpenForNewBooking(user);
            bookings.save(booking(user));
        }));
        Thread.sleep(1500);
        assertThat(creator.isDone()).as("creation must wait for the close").isFalse();
        mayCommit.countDown();
        closer.get(20, TimeUnit.SECONDS);

        assertThatThrownBy(() -> creator.get(20, TimeUnit.SECONDS)).hasRootCauseInstanceOf(AccountClosingException.class);
        assertThat(bookings.findAll().stream().filter(b -> b.getUserId() == user)).isEmpty();
    }

    @Test
    void closeIsIdempotentAndBlockedLeavesTheGateOpen() {
        long user = USERS.incrementAndGet();
        Booking pending = bookings.save(booking(user));

        assertThat(gates.closeIfNoOpenBookings(user).outcome()).isEqualTo(UserDeletionGateService.Outcome.BLOCKED);
        assertThat(gates.closeIfNoOpenBookings(user).outcome()).isEqualTo(UserDeletionGateService.Outcome.BLOCKED);
        assertThat(gateRepository.findById(user)).get().extracting("closed").isEqualTo(false);

        pending.cancel("test");
        bookings.save(pending);
        assertThat(gates.closeIfNoOpenBookings(user).outcome()).isEqualTo(UserDeletionGateService.Outcome.CLOSED);
        assertThat(gates.closeIfNoOpenBookings(user).outcome()).isEqualTo(UserDeletionGateService.Outcome.CLOSED);
        assertThat(gates.closeIfNoOpenBookings(user).outcome()).isEqualTo(UserDeletionGateService.Outcome.CLOSED);
    }

    @Test
    void openStatusMatrix() {
        LocalDate today = LocalDate.of(2026, 11, 28);
        // PENDING
        long pendingUser = USERS.incrementAndGet();
        bookings.save(booking(pendingUser));
        // PAYMENT_IN_PROGRESS
        long payingUser = USERS.incrementAndGet();
        Booking paying = booking(payingUser);
        paying.beginPayment();
        bookings.save(paying);
        // CANCELLATION_PENDING
        long cancellingUser = USERS.incrementAndGet();
        Booking cancelling = booking(cancellingUser);
        cancelling.requireCancellation("x");
        bookings.save(cancelling);
        // CONFIRMED upcoming, CONFIRMED checking out today, CONFIRMED checked out earlier, CANCELLED
        long upcomingUser = USERS.incrementAndGet();
        Booking upcoming = booking(upcomingUser);
        upcoming.confirm(1L, "P1");
        bookings.save(upcoming);
        long todayUser = USERS.incrementAndGet();
        Booking checkoutToday = booking(todayUser, today.minusDays(2), today);
        checkoutToday.confirm(2L, "P2");
        bookings.save(checkoutToday);
        long pastUser = USERS.incrementAndGet();
        Booking past = booking(pastUser, today.minusDays(10), today.minusDays(7));
        past.confirm(3L, "P3");
        bookings.save(past);
        long cancelledUser = USERS.incrementAndGet();
        Booking cancelled = booking(cancelledUser);
        cancelled.cancel("x");
        bookings.save(cancelled);

        for (long blocked : new long[] {pendingUser, payingUser, cancellingUser, upcomingUser, todayUser}) {
            assertThat(gates.closeIfNoOpenBookings(blocked).outcome()).as("user " + blocked)
                    .isEqualTo(UserDeletionGateService.Outcome.BLOCKED);
        }
        for (long free : new long[] {pastUser, cancelledUser}) {
            assertThat(gates.closeIfNoOpenBookings(free).outcome()).as("user " + free)
                    .isEqualTo(UserDeletionGateService.Outcome.CLOSED);
        }
    }

    @Test
    void manyThreadsCreatingTheSameGateRowAllSucceed() throws Exception {
        long user = USERS.incrementAndGet();
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> runs = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            runs.add(pool.submit(() -> {
                await(start);
                gates.ensureGate(user);
            }));
        }
        start.countDown();
        for (Future<?> run : runs) {
            run.get(20, TimeUnit.SECONDS);
        }
        assertThat(gateRepository.findById(user)).isPresent();
    }

    /** H2 takes an exclusive lock for PESSIMISTIC_READ, so shared-lock behaviour can only be proven on PostgreSQL. */
    @Test
    @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named = "GV_PG_URL", matches = ".+")
    void parallelCreationsForTheSameUserDoNotBlockEachOther() throws Exception {
        long user = USERS.incrementAndGet();
        gates.ensureGate(user);
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        CountDownLatch bothHoldShare = new CountDownLatch(2);
        List<Future<?>> runs = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            runs.add(pool.submit(() -> tx.executeWithoutResult(status -> {
                gates.requireOpenForNewBooking(user);
                bothHoldShare.countDown();
                await(bothHoldShare);
                bookings.save(booking(user));
            })));
        }
        for (Future<?> run : runs) {
            run.get(20, TimeUnit.SECONDS);
        }
        assertThat(bookings.findAll().stream().filter(b -> b.getUserId() == user)).hasSize(2);
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(30, TimeUnit.SECONDS)) {
                throw new IllegalStateException("latch timeout");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
