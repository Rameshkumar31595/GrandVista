package com.grandvista.authservice.verification;

public class InvalidVerificationException extends RuntimeException {
    public InvalidVerificationException(String message) {
        super(message);
    }
}
