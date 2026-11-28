package com.grandvista.bookingservice.notification;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.mail.javamail.JavaMailSender;

import java.time.Clock;

/**
 * MAIL_TRANSPORT=gmail-api switches the application mail sender from SMTP to the Gmail API (HTTPS). Default is SMTP.
 * If a credential is missing no sender is created, so the e-mail features report "not configured" and stay off.
 */
@Configuration
@ConditionalOnProperty(name = "grandvista.mail.transport", havingValue = "gmail-api")
class GmailApiMailConfig {

    @Bean
    JavaMailSender gmailApiMailSender(
            @Value("${grandvista.mail.gmail.client-id:}") String clientId,
            @Value("${grandvista.mail.gmail.client-secret:}") String clientSecret,
            @Value("${grandvista.mail.gmail.refresh-token:}") String refreshToken,
            @Value("${grandvista.mail.gmail.token-url:https://oauth2.googleapis.com/token}") String tokenUrl,
            @Value("${grandvista.mail.gmail.send-url:https://gmail.googleapis.com/gmail/v1/users/me/messages/send}") String sendUrl) {
        return new GmailApiMailSender(clientId, clientSecret, refreshToken, tokenUrl, sendUrl, Clock.systemUTC());
    }
}
