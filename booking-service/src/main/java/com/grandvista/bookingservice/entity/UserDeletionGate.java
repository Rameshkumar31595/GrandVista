package com.grandvista.bookingservice.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * Per-user coordination row for account deletion. Creating a booking takes a shared lock on this row, closing the
 * gate takes an exclusive one, so "count the user's open bookings and close the gate" cannot interleave with
 * "insert a new booking for that user". Once closed the user can never get a new booking.
 */
@Entity
@Table(name = "user_deletion_gates")
public class UserDeletionGate {

    @Id
    @Column(name = "user_id")
    private Long userId;

    @Column(nullable = false)
    private boolean closed;

    protected UserDeletionGate() {
    }

    public UserDeletionGate(Long userId) {
        this.userId = userId;
    }

    public Long getUserId() {
        return userId;
    }

    public boolean isClosed() {
        return closed;
    }

    public void close() {
        this.closed = true;
    }
}
