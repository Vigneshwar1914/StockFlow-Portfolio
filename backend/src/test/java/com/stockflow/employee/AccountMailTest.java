package com.stockflow.employee;

import org.junit.jupiter.api.Test;
import org.springframework.mail.javamail.JavaMailSenderImpl;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AccountMailTest {
    @Test void activationEmailContainsConfiguredLinkAndManualSingleUseCode() throws Exception {
        try (var sink = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
             var pool = Executors.newSingleThreadExecutor()) {
            sink.setSoTimeout(5000);
            var sender = new JavaMailSenderImpl();
            sender.setHost(sink.getInetAddress().getHostAddress());
            sender.setPort(sink.getLocalPort());
            var mail = new AccountMail(sender, "sender@stockflow.test", "https://localhost:4200");
            String token = "A".repeat(43);
            var received = pool.submit(() -> receive(sink));
            try {
                mail.send("recipient@stockflow.test", true, token);
                String body = received.get(10, TimeUnit.SECONDS);
                assertThat(body).contains("https://localhost:4200/auth/activate#token=" + token);
                assertThat(body).contains("single-use activation code");
                assertThat(body).contains(token);
                assertThat(body).contains("24 hours");
                assertThat(body).doesNotContain("/api/auth/activation?token=");
            } finally { mail.stop(); }
        }
    }

    @Test void localSmtpReceivesSingleUseCode() throws Exception {
        try (var sink = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
             var pool = Executors.newSingleThreadExecutor()) {
            sink.setSoTimeout(5000);
            var sender = new JavaMailSenderImpl();
            sender.setHost(sink.getInetAddress().getHostAddress());
            sender.setPort(sink.getLocalPort());
            var mail = new AccountMail(sender, "sender@stockflow.test", "https://localhost:4200");
            String token = UUID.randomUUID().toString();
            var received = pool.submit(() -> receive(sink));
            try {
                mail.send("recipient@stockflow.test", false, token);
                String body = received.get(10, TimeUnit.SECONDS);
                assertThat(body.contains(token)).isTrue();
                assertThat(body.contains("15 minutes")).isTrue();
            } finally { mail.stop(); }
        }
    }

    @Test void activationLinkConfigurationMustUseAnHttpsBaseWithoutUserInfoOrQuery() {
        var sender = new JavaMailSenderImpl();
        assertThatThrownBy(() -> new AccountMail(sender, "sender@stockflow.test", "http://localhost:4200"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("STOCKFLOW_FRONTEND_BASE_URL must be an HTTPS origin or base path.");
        assertThatThrownBy(() -> new AccountMail(sender, "sender@stockflow.test", "https://user@localhost:4200"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("STOCKFLOW_FRONTEND_BASE_URL must be an HTTPS origin or base path.");
        assertThatThrownBy(() -> new AccountMail(sender, "sender@stockflow.test", "https://localhost:4200?next=evil"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("STOCKFLOW_FRONTEND_BASE_URL must be an HTTPS origin or base path.");
    }

    private String receive(ServerSocket sink) throws IOException {
        try (var socket = sink.accept();
             var reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
             var writer = new PrintWriter(socket.getOutputStream(), true, StandardCharsets.US_ASCII)) {
            socket.setSoTimeout(5000);
            writer.println("220 localhost");
            var body = new StringBuilder();
            for (String line; (line = reader.readLine()) != null;) {
                if (line.equals("QUIT")) {
                    writer.println("221 bye");
                    break;
                }
                if (line.equals("DATA")) {
                    writer.println("354 end with dot");
                    while ((line = reader.readLine()) != null && !line.equals(".")) body.append(line).append('\n');
                }
                writer.println("250 OK");
            }
            return body.toString();
        }
    }
}
