package com.grandvista.paymentservice.security;

/** The Auth Service could not be asked whether the account is still valid. Requests are refused (fail closed). */
public class AccountCheckUnavailableException extends RuntimeException {

    public AccountCheckUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
