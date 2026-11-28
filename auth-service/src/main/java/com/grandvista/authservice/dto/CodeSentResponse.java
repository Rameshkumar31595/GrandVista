package com.grandvista.authservice.dto;

public record CodeSentResponse(String message, long expiresInSeconds, long resendAfterSeconds) {
}
