package com.grandvista.bookingservice.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

/**
 * A reservation. roomId, hotelId, holdId, userId and paymentId are identifiers owned by OTHER
 * services and are stored as plain values - there are no cross-database foreign keys.
 * Hotel name / room number are a snapshot taken at booking time for display purposes.
 */
@Entity
@Table(name = "bookings", indexes = {
        @Index(name = "idx_bookings_user", columnList = "user_id"),
        @Index(name = "idx_bookings_status", columnList = "status")
})
public class Booking {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "room_id", nullable = false)
    private Long roomId;

    @Column(name = "hotel_id", nullable = false)
    private Long hotelId;

    @Column(name = "hotel_name", nullable = false, length = 120)
    private String hotelName;

    @Column(name = "room_number", nullable = false, length = 20)
    private String roomNumber;

    @Column(name = "room_type", nullable = false, length = 20)
    private String roomType;

    @Column(name = "check_in", nullable = false)
    private LocalDate checkIn;

    @Column(name = "check_out", nullable = false)
    private LocalDate checkOut;

    @Column(name = "number_of_guests", nullable = false)
    private int numberOfGuests;

    @Column(name = "total_amount", nullable = false, precision = 12, scale = 2)
    private BigDecimal totalAmount;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private BookingStatus status;

    @Column(name = "status_reason", length = 255)
    private String statusReason;

    /** Room Service reservation hold that blocks the dates. */
    @Column(name = "hold_id", nullable = false)
    private Long holdId;

    /** Payment must be completed before this instant, otherwise the hold lapses. */
    @Column(name = "hold_expires_at")
    private Instant holdExpiresAt;

    @Column(name = "payment_id")
    private Long paymentId;

    @Column(name = "payment_reference", length = 40)
    private String paymentReference;

    /** Contact copied from the guest's login token when the booking is made (used for the confirmation email). */
    @Column(name = "guest_email", length = 254)
    private String guestEmail;

    @Column(name = "guest_name", length = 120)
    private String guestName;

    /** Set once the confirmation email was handed to the mail server. Null = not sent yet. Nullable on purpose
     *  so ddl-auto can add the columns to existing rows. */
    @Column(name = "confirmation_email_sent_at")
    private Instant confirmationEmailSentAt;

    @Column(name = "confirmation_email_attempts")
    private Integer confirmationEmailAttempts;

    @Column(name = "confirmation_email_last_attempt_at")
    private Instant confirmationEmailLastAttemptAt;

    /** Same tracking for the cancellation email (sent only if the guest was told the booking was confirmed). */
    @Column(name = "cancellation_email_sent_at")
    private Instant cancellationEmailSentAt;

    @Column(name = "cancellation_email_attempts")
    private Integer cancellationEmailAttempts;

    @Column(name = "cancellation_email_last_attempt_at")
    private Instant cancellationEmailLastAttemptAt;

    /** Optimistic-locking version: protects against lost updates on concurrent status changes. */
    @Version
    private long version;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected Booking() {
        // required by JPA
    }

    public Booking(Long userId, Long roomId, Long hotelId, String hotelName, String roomNumber, String roomType,
                   LocalDate checkIn, LocalDate checkOut, int numberOfGuests, BigDecimal totalAmount,
                   Long holdId, Instant holdExpiresAt) {
        this.userId = userId;
        this.roomId = roomId;
        this.hotelId = hotelId;
        this.hotelName = hotelName;
        this.roomNumber = roomNumber;
        this.roomType = roomType;
        this.checkIn = checkIn;
        this.checkOut = checkOut;
        this.numberOfGuests = numberOfGuests;
        this.totalAmount = totalAmount;
        this.holdId = holdId;
        this.holdExpiresAt = holdExpiresAt;
        this.status = BookingStatus.PENDING;
        this.statusReason = "Awaiting payment";
    }

    @PrePersist
    void onCreate() {
        createdAt = Instant.now();
        updatedAt = createdAt;
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = Instant.now();
    }

    public void confirm(Long paymentId, String paymentReference) {
        this.status = BookingStatus.CONFIRMED;
        this.statusReason = "Payment received and room confirmed";
        this.paymentId = paymentId;
        this.paymentReference = paymentReference;
        this.holdExpiresAt = null;
    }

    public void cancel(String reason) {
        this.status = BookingStatus.CANCELLED;
        this.statusReason = reason;
        this.holdExpiresAt = null;
    }

    /** The guest pressed "Pay": from now on only the payment outcome may move the booking forward. */
    public void beginPayment() {
        this.status = BookingStatus.PAYMENT_IN_PROGRESS;
        this.statusReason = "Payment in progress";
    }

    /** The Payment Service definitively rejected the request without charging: the guest may try again. */
    public void revertToPending() {
        this.status = BookingStatus.PENDING;
        this.statusReason = "Awaiting payment";
    }

    /** Cancellation decided, but the refund and/or room release still have to be completed. */
    public void requireCancellation(String reason) {
        this.status = BookingStatus.CANCELLATION_PENDING;
        this.statusReason = reason;
    }

    /** Refund (if any) and room release are done. */
    public void completeCancellation() {
        this.status = BookingStatus.CANCELLED;
        if (paymentId != null) {
            this.statusReason = statusReason + " - payment refunded";
        }
        this.holdExpiresAt = null;
    }

    public void recordPayment(Long paymentId, String paymentReference) {
        this.paymentId = paymentId;
        this.paymentReference = paymentReference;
    }

    public boolean isHoldExpired(Instant now) {
        return status == BookingStatus.PENDING && holdExpiresAt != null && !holdExpiresAt.isAfter(now);
    }

    private static final java.util.regex.Pattern EMAIL = java.util.regex.Pattern.compile("^[^\\s@<>,;\"]+@[^\\s@<>,;\"]+$");

    /** Stores the guest's contact only if the address looks like one (also blocks header-injection characters). */
    public void setGuestContact(String email, String name) {
        if (email != null && email.trim().length() <= 254 && EMAIL.matcher(email.trim()).matches()) {
            this.guestEmail = email.trim();
        }
        if (name != null && !name.isBlank()) {
            String clean = name.replaceAll("[\\r\\n]", " ").trim();
            this.guestName = clean.length() > 120 ? clean.substring(0, 120) : clean;
        }
    }

    /**
     * Claims the right to send the confirmation email. Must be called under the row lock. Returns false when the
     * booking is not CONFIRMED, has no address, was already sent, used all attempts, or another attempt started
     * less than {@code retryDelay} ago. A claim uses up one attempt, so a crash or SMTP error can never loop.
     */
    public boolean claimConfirmationEmail(Instant now, int maxAttempts, java.time.Duration retryDelay) {
        int attempts = confirmationEmailAttempts == null ? 0 : confirmationEmailAttempts;
        if (status != BookingStatus.CONFIRMED || guestEmail == null || confirmationEmailSentAt != null
                || attempts >= maxAttempts) {
            return false;
        }
        if (confirmationEmailLastAttemptAt != null
                && confirmationEmailLastAttemptAt.plus(retryDelay).isAfter(now)) {
            return false;
        }
        this.confirmationEmailAttempts = attempts + 1;
        this.confirmationEmailLastAttemptAt = now;
        return true;
    }

    /**
     * Claims the right to send the cancellation email (call under the row lock). Every CANCELLED booking that has a
     * guest address qualifies (paid or unpaid), independent of whether the confirmation email was ever sent.
     */
    public boolean claimCancellationEmail(Instant now, int maxAttempts, java.time.Duration retryDelay) {
        int attempts = cancellationEmailAttempts == null ? 0 : cancellationEmailAttempts;
        if (status != BookingStatus.CANCELLED || guestEmail == null
                || cancellationEmailSentAt != null || attempts >= maxAttempts) {
            return false;
        }
        if (cancellationEmailLastAttemptAt != null && cancellationEmailLastAttemptAt.plus(retryDelay).isAfter(now)) {
            return false;
        }
        this.cancellationEmailAttempts = attempts + 1;
        this.cancellationEmailLastAttemptAt = now;
        return true;
    }

    /** True when money was taken and returned: completeCancellation() only adds this suffix when a payment existed. */
    public boolean wasRefunded() {
        return status == BookingStatus.CANCELLED && statusReason != null && statusReason.endsWith("payment refunded");
    }

    /** True when no payment was ever recorded on the booking. */
    public boolean hasNoPayment() {
        return paymentId == null;
    }

    public void markCancellationEmailSent(Instant now) {
        this.cancellationEmailSentAt = now;
    }

    public Instant getCancellationEmailSentAt() {
        return cancellationEmailSentAt;
    }

    public int getCancellationEmailAttempts() {
        return cancellationEmailAttempts == null ? 0 : cancellationEmailAttempts;
    }

    public void markConfirmationEmailSent(Instant now) {
        this.confirmationEmailSentAt = now;
    }

    public String getGuestEmail() {
        return guestEmail;
    }

    public String getGuestName() {
        return guestName;
    }

    public Instant getConfirmationEmailSentAt() {
        return confirmationEmailSentAt;
    }

    public int getConfirmationEmailAttempts() {
        return confirmationEmailAttempts == null ? 0 : confirmationEmailAttempts;
    }

    public Long getId() {
        return id;
    }

    public Long getUserId() {
        return userId;
    }

    public Long getRoomId() {
        return roomId;
    }

    public Long getHotelId() {
        return hotelId;
    }

    public String getHotelName() {
        return hotelName;
    }

    public String getRoomNumber() {
        return roomNumber;
    }

    public String getRoomType() {
        return roomType;
    }

    public LocalDate getCheckIn() {
        return checkIn;
    }

    public LocalDate getCheckOut() {
        return checkOut;
    }

    public int getNumberOfGuests() {
        return numberOfGuests;
    }

    public BigDecimal getTotalAmount() {
        return totalAmount;
    }

    public BookingStatus getStatus() {
        return status;
    }

    public String getStatusReason() {
        return statusReason;
    }

    public Long getHoldId() {
        return holdId;
    }

    public Instant getHoldExpiresAt() {
        return holdExpiresAt;
    }

    public Long getPaymentId() {
        return paymentId;
    }

    public String getPaymentReference() {
        return paymentReference;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
