package com.grandvista.bookingservice.notification;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mail.MailSendException;
import org.springframework.mail.SimpleMailMessage;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Gmail API sender against a fake local HTTP server: no Google, no network, no real mail. */
class GmailApiMailSenderTest {

    private HttpServer server;
    private final AtomicInteger tokenCalls = new AtomicInteger();
    private final AtomicInteger sendCalls = new AtomicInteger();
    private final List<String> tokenForms = new ArrayList<>();
    private final List<String> sendAuth = new ArrayList<>();
    private final List<String> sendBodies = new ArrayList<>();
    private volatile int tokenStatus = 200;
    private volatile int[] sendStatuses = {200};

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/token", ex -> {
            tokenCalls.incrementAndGet();
            tokenForms.add(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] body = ("{\"access_token\":\"AT-" + tokenCalls.get() + "\",\"expires_in\":3600}")
                    .getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(tokenStatus, body.length);
            ex.getResponseBody().write(body);
            ex.close();
        });
        server.createContext("/send", ex -> {
            int call = sendCalls.getAndIncrement();
            sendAuth.add(ex.getRequestHeaders().getFirst("Authorization"));
            sendBodies.add(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            int status = sendStatuses[Math.min(call, sendStatuses.length - 1)];
            byte[] body = "{\"error\":\"details that must never be surfaced\"}".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(status, body.length);
            ex.getResponseBody().write(body);
            ex.close();
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private GmailApiMailSender sender() {
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        GmailApiMailSender s = new GmailApiMailSender("CID", "CSECRET-xyz", "REFRESH-abc", base + "/token",
                base + "/send", Clock.systemUTC());
        s.setDefaultEncoding("UTF-8");
        return s;
    }

    private static SimpleMailMessage message() {
        SimpleMailMessage m = new SimpleMailMessage();
        m.setFrom("sender@example.com");
        m.setTo("guest@example.com");
        m.setSubject("Test subject");
        m.setText("Hello there, code 123456");
        return m;
    }

    private String decodedRaw(int index) {
        String body = sendBodies.get(index);
        String raw = body.replaceAll("^\\{\"raw\":\"|\"\\}$", "");
        return new String(Base64.getUrlDecoder().decode(raw), StandardCharsets.UTF_8);
    }

    @Test
    void sendsAMimeMessageWithBearerTokenFromARefreshTokenGrant() {
        sender().send(message());

        assertThat(tokenForms.get(0)).contains("grant_type=refresh_token", "refresh_token=REFRESH-abc",
                "client_id=CID");
        assertThat(sendAuth).containsExactly("Bearer AT-1");
        String mime = decodedRaw(0);
        assertThat(mime).contains("From: sender@example.com", "To: guest@example.com", "Subject: Test subject",
                "Hello there, code 123456");
    }

    @Test
    void cachesTheAccessTokenAcrossSends() {
        GmailApiMailSender s = sender();
        s.send(message());
        s.send(message());
        assertThat(tokenCalls.get()).isEqualTo(1);
        assertThat(sendCalls.get()).isEqualTo(2);
    }

    @Test
    void anExpiredTokenIsRefreshedOnceAndTheSendRetried() {
        sendStatuses = new int[]{401, 200};
        sender().send(message());
        assertThat(tokenCalls.get()).isEqualTo(2);
        assertThat(sendAuth).containsExactly("Bearer AT-1", "Bearer AT-2");
    }

    @Test
    void persistentRejectionFailsWithoutRetryLoopOrLeakingBodies() {
        sendStatuses = new int[]{401, 401};
        assertThatThrownBy(() -> sender().send(message())).isInstanceOf(MailSendException.class)
                .hasMessageContaining("HTTP 401").hasMessageNotContaining("details that must never");
        assertThat(sendCalls.get()).isEqualTo(2);
    }

    @Test
    void serverErrorFailsOnceSoTheNotifierRetryRulesApply() {
        sendStatuses = new int[]{500};
        assertThatThrownBy(() -> sender().send(message())).isInstanceOf(MailSendException.class)
                .hasMessageContaining("HTTP 500");
        assertThat(sendCalls.get()).isEqualTo(1);
    }

    @Test
    void failedTokenRefreshNeverLeaksCredentialsAndSendsNothing() {
        tokenStatus = 400;
        assertThatThrownBy(() -> sender().send(message())).isInstanceOf(MailSendException.class)
                .hasMessageContaining("token refresh failed")
                .hasMessageNotContaining("REFRESH-abc").hasMessageNotContaining("CSECRET");
        assertThat(sendCalls.get()).isZero();
    }
}
