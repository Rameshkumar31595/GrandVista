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

    @Override
    public void sendAccountDeleted(String toEmail) {
        JavaMailSender mailSender = sender.getIfAvailable();
        if (mailSender == null || !isConfigured()) {
            throw new IllegalStateException("mail not configured");
        }
        mailSender.send(buildDeletedMessage(properties.from(), toEmail));
    }

    @Override
    public void sendPasswordResetCode(String toEmail, String code, Duration validFor) {
        JavaMailSender mailSender = sender.getIfAvailable();
        if (mailSender == null || !isConfigured()) {
            throw new IllegalStateException("mail not configured");
        }
        mailSender.send(buildPasswordResetMessage(properties.from(), toEmail, code, validFor));
    }

    static SimpleMailMessage buildPasswordResetMessage(String from, String toEmail, String code, Duration validFor) {
        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom(from);
        message.setTo(toEmail);
        message.setSubject("Reset your GrandVista password");
        message.setText("""
                Hello,

                We received a request to reset your GrandVista password.

                Your password reset code is: %s

                It is valid for %d minutes. Enter it on the reset page together with your new password.

                If you did not ask for this, you can ignore this email. Your password stays the same.
                """.formatted(code, validFor.toMinutes()));
        return message;
    }

    static SimpleMailMessage buildDeletedMessage(String from, String toEmail) {
        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom(from);
        message.setTo(toEmail);
        message.setSubject(DELETED_SUBJECT);
        message.setText(DELETED_BODY);
        return message;
    }

    static final String DELETED_SUBJECT = "GrandVista account deleted";
    static final String DELETED_BODY =
            "Your GrandVista account has been deleted. For more information, please contact your administrator.";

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
