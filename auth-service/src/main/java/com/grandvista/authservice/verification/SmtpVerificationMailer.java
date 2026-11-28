package com.grandvista.authservice.verification;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;

import java.time.Duration;

@Component
public class SmtpVerificationMailer implements VerificationMailer {

    private final ObjectProvider<JavaMailSender> sender;
    private final EmailVerificationProperties properties;

    public SmtpVerificationMailer(ObjectProvider<JavaMailSender> sender, EmailVerificationProperties properties) {
        this.sender = sender;
        this.properties = properties;
    }

    @Override
    public boolean isConfigured() {
        return sender.getIfAvailable() != null && properties.from() != null && !properties.from().isBlank();
    }

    @Override
    public void sendCode(String toEmail, String code, Duration validFor) {
        JavaMailSender mailSender = sender.getIfAvailable();
        if (mailSender == null || !isConfigured()) {
            throw new IllegalStateException("mail not configured");
        }
        mailSender.send(buildMessage(properties.from(), toEmail, code, validFor));
    }

    static SimpleMailMessage buildMessage(String from, String toEmail, String code, Duration validFor) {
        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom(from);
        message.setTo(toEmail);
        message.setSubject("Your GrandVista verification code");
        message.setText("""
                Hello,

                Welcome to GrandVista! We're glad to see you on board.

                Your GrandVista verification code is: %s

                It is valid for %d minutes. Enter it on the sign-up page to confirm this email address.

                If you did not try to create a GrandVista account, you can ignore this email.
                """.formatted(code, validFor.toMinutes()));
        return message;
    }
}
