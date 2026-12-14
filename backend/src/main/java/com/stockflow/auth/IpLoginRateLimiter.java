package com.stockflow.auth;

import org.springframework.stereotype.Service;
import jakarta.servlet.http.HttpServletRequest;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** Persistent per-peer fixed-window limiter; forwarded headers are deliberately not accepted here. */
@Service
public class IpLoginRateLimiter {
    static final int LIMIT = 30;
    static final int WINDOW_SECONDS = 60;
    private final IpLoginRateCounter counter;

    public IpLoginRateLimiter(IpLoginRateCounter counter) {
        this.counter = counter;
    }

    public void checkAndCount(HttpServletRequest request) {
        checkAndCount(request.getRemoteAddr());
    }

    void checkAndCount(String socketPeerAddress) {
        byte[] ipHash = hashAddress(socketPeerAddress);
        IpLoginRateCounter.RateDecision decision = counter.count(ipHash);
        if (decision.limited()) throw new IpLoginRateLimitException(decision.retryAfterSeconds());
    }

    static byte[] hashAddress(String address) {
        if (address == null || address.isBlank() || !address.matches("[0-9a-fA-F:.]+")) {
            throw new IllegalArgumentException("A numeric socket peer address is required.");
        }
        try {
            byte[] canonicalAddress;
            if (address.contains(":")) {
                canonicalAddress = InetAddress.getByName(address).getAddress();
            } else {
                String[] octets = address.split("\\.", -1);
                if (octets.length != 4) throw new IllegalArgumentException("A numeric socket peer address is required.");
                canonicalAddress = new byte[4];
                for (int i = 0; i < octets.length; i++) {
                    if (!octets[i].matches("[0-9]{1,3}")) throw new IllegalArgumentException("A numeric socket peer address is required.");
                    int value = Integer.parseInt(octets[i]);
                    if (value > 255) throw new IllegalArgumentException("A numeric socket peer address is required.");
                    canonicalAddress[i] = (byte) value;
                }
            }
            return MessageDigest.getInstance("SHA-256").digest(canonicalAddress);
        } catch (UnknownHostException exception) {
            throw new IllegalArgumentException("A numeric socket peer address is required.");
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable.", exception);
        }
    }
}
