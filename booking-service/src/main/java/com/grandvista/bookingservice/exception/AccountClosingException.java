package com.grandvista.bookingservice.exception;

/** The guest's account is being deleted, so no new booking can be created for it (HTTP 409). */
public class AccountClosingException extends BusinessRuleException {

    public AccountClosingException(Long userId) {
        super("This account is being deleted and cannot create new bookings");
    }
}
