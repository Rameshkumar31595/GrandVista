package com.grandvista.authservice.client;

/** Booking-side half of deleting a user. Idempotent: asking again after a timeout is always safe. */
public interface BookingGate {

    /** @return closed=true when the user has no open bookings and can no longer create any; else the open count. */
    GateResult closeIfNoOpenBookings(long userId);

    record GateResult(boolean closed, long openBookings) { }
}
