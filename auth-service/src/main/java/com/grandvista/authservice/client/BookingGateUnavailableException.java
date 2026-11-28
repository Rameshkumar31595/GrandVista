package com.grandvista.authservice.client;

/** The Booking Service did not give a usable answer; the outcome of the gate call is unknown. */
public class BookingGateUnavailableException extends RuntimeException {

    public BookingGateUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
