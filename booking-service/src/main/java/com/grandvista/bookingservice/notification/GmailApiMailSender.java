package com.grandvista.bookingservice.notification;

import jakarta.mail.internet.MimeMessage;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSenderImpl;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Sends mail through the Gmail API over HTTPS (port 443), because Render's free web services block SMTP ports.
 * It plugs in as the application's JavaMailSender, so the rest of the code does not change.
 * <ul>
 *   <li>Uses an OAuth refresh token for the sender account (kept in environment variables / the vault, never logged).</li>
 *   <li>Access tokens are cached until shortly before they expire; one 401 triggers one token refresh and one retry.</li>
 *   <li>Errors carry only the HTTP status, never response bodies or credentials.</li>
 * </ul>
 */
public class GmailApiMailSender extends JavaMailSenderImpl {

    private static final Pattern ACCESS_TOKEN = Pattern.compile("\"access_token\"\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern EXPIRES_IN = Pattern.compile("\"expires_in\"\\s*:\\s*(\\d+)");

    private final String clientId;
    private final String clientSecret;
    private final String refreshToken;
    private final String tokenUrl;
    private final String sendUrl;
    private final HttpClient http;
    private final Clock clock;
    private String accessToken;
    private Instant accessTokenExpiresAt = Instant.EPOCH;

    public GmailApiMailSender(String clientId, String clientSecret, String refreshToken, String tokenUrl,
                              String sendUrl, Clock clock) {
        this.clientId = clientId;
        this.clientSecret = clientSecret;
        this.refreshToken = refreshToken;
        this.tokenUrl = tokenUrl;
        this.sendUrl = sendUrl;
        this.clock = clock;
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    }

    @Override
    protected void doSend(MimeMessage[] mimeMessages, Object[] originalMessages) {
        for (MimeMessage message : mimeMessages) {
            try {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                message.writeTo(out);
                String raw = Base64.getUrlEncoder().withoutPadding().encodeToString(out.toByteArray());
                int status = post(raw, false);
                if (status == 401) {
                    status = post(raw, true);              // token may have been revoked or expired early: refresh once
                }
                if (status / 100 != 2) {
                    throw new MailSendException("Gmail API rejected the message (HTTP " + status + ")");
                }
            } catch (MailSendException ex) {
                throw ex;
            } catch (Exception ex) {
                throw new MailSendException("Gmail API send failed (" + ex.getClass().getSimpleName() + ")");
            }
        }
    }

    private int post(String raw, boolean forceRefresh) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(sendUrl))
                .timeout(Duration.ofSeconds(10))
                .header("Authorization", "Bearer " + accessToken(forceRefresh))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"raw\":\"" + raw + "\"}"))
                .build();
        return http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    private synchronized String accessToken(boolean forceRefresh) throws Exception {
        Instant now = clock.instant();
        if (!forceRefresh && accessToken != null && now.isBefore(accessTokenExpiresAt.minusSeconds(60))) {
            return accessToken;
        }
        String form = "client_id=" + enc(clientId) + "&client_secret=" + enc(clientSecret)
                + "&refresh_token=" + enc(refreshToken) + "&grant_type=refresh_token";
        HttpRequest request = HttpRequest.newBuilder(URI.create(tokenUrl))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form))
                .build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() / 100 != 2) {
            accessToken = null;
            throw new MailSendException("Gmail token refresh failed (HTTP " + response.statusCode() + ")");
        }
        Matcher token = ACCESS_TOKEN.matcher(response.body());
        if (!token.find()) {
            throw new MailSendException("Gmail token refresh returned no access token");
        }
        Matcher expires = EXPIRES_IN.matcher(response.body());
        long seconds = expires.find() ? Long.parseLong(expires.group(1)) : 300;
        accessToken = token.group(1);
        accessTokenExpiresAt = now.plusSeconds(seconds);
        return accessToken;
    }

    private static String enc(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
