package com.stockflow.employee;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.net.URI;

@Component
class AccountMail {
    private static final Logger log = LoggerFactory.getLogger(AccountMail.class);
    private final JavaMailSender sender;
    private final String from;
    private final String frontendBaseUrl;
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(32), Thread.ofPlatform().daemon().name("account-mail").factory());

    AccountMail(JavaMailSender sender, @Value("${stockflow.mail.from}") String from,
                @Value("${stockflow.mail.frontend-base-url}") String frontendBaseUrl) {
        this.sender = sender;
        this.from = from;
        this.frontendBaseUrl = validateFrontendBaseUrl(frontendBaseUrl);
    }

    void send(String recipient, boolean activation, String token) {
        String instructions = activation
                ? "Use this secure link to set your password and activate your StockFlow account. "
                    + "If the link does not open, enter the single-use activation code below. "
                    + "The link and code expire in 24 hours.\n\nActivation link:\n" + activationLink(token)
                    + "\n\nSingle-use activation code:"
                : "Your single-use code expires in 15 minutes.";
        sendMessage(recipient, activation ? "Activate your StockFlow account" : "Reset your StockFlow password",
                instructions, token);
    }

    void sendEmailChange(String recipient, String token) {
        sendMessage(recipient, "Verify your new StockFlow email address",
                "Your single-use verification code expires in 24 hours.", token);
    }

    void notifyEmailChanged(String recipient) {
        sendMessage(recipient, "Your StockFlow email address changed",
                "The email address on your StockFlow account was changed. Contact your administrator if you did not expect this.", null);
    }

    private void sendMessage(String recipient, String subject, String instructions, String token) {
        try {
            worker.execute(() -> {
                try {
                    var message = new SimpleMailMessage();
                    message.setFrom(from);
                    message.setTo(recipient);
                    message.setSubject(subject);
                    message.setText(instructions + (token == null ? "" : "\n\n" + token));
                    sender.send(message);
                } catch (RuntimeException failed) {
                    log.warn("Account email delivery failed. A new request is required.");
                }
            });
        } catch (RejectedExecutionException busy) {
            log.warn("Account email queue unavailable. A new request is required.");
        }
    }

    private String activationLink(String token) {
        if (token == null || !token.matches("[A-Za-z0-9_-]{43}")) {
            throw new IllegalArgumentException("Activation code is invalid.");
        }
        return frontendBaseUrl + "/auth/activate#token=" + token;
    }

    private static String validateFrontendBaseUrl(String configured) {
        try {
            URI uri = URI.create(configured == null ? "" : configured.strip());
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null ||
                    uri.getHost().isBlank() || uri.getUserInfo() != null || uri.getRawQuery() != null ||
                    uri.getRawFragment() != null) {
                throw new IllegalArgumentException();
            }
            return uri.toString().replaceAll("/+$", "");
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("STOCKFLOW_FRONTEND_BASE_URL must be an HTTPS origin or base path.");
        }
    }

    @PreDestroy void stop() { worker.shutdownNow(); }
}
