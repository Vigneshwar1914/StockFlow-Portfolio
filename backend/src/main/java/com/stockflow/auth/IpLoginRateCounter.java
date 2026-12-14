package com.stockflow.auth;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;

@Service
class IpLoginRateCounter {
    private final JdbcTemplate jdbc;
    private final Clock clock;

    IpLoginRateCounter(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    // Avoid InnoDB range gap locks during pruning while keeping the per-peer upsert atomic.
    @Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED)
    RateDecision count(byte[] ipHash) {
        long epoch = clock.instant().getEpochSecond();
        long bucketEpoch = Math.floorDiv(epoch, IpLoginRateLimiter.WINDOW_SECONDS)
                * IpLoginRateLimiter.WINDOW_SECONDS;
        Instant bucket = Instant.ofEpochSecond(bucketEpoch);
        jdbc.update("DELETE FROM login_ip_windows WHERE window_started_at < ?", java.sql.Timestamp.from(bucket));
        jdbc.update("INSERT INTO login_ip_windows (ip_hash, window_started_at, request_count) VALUES (?, ?, 1) "
                        + "AS incoming ON DUPLICATE KEY UPDATE request_count = "
                        + "CASE WHEN login_ip_windows.window_started_at < incoming.window_started_at THEN 1 "
                        + "ELSE LEAST(login_ip_windows.request_count + 1, 31) END, "
                        + "window_started_at = GREATEST(login_ip_windows.window_started_at, incoming.window_started_at)",
                ipHash, java.sql.Timestamp.from(bucket));
        WindowCount row = jdbc.queryForObject("SELECT request_count, window_started_at FROM login_ip_windows WHERE ip_hash = ?",
                (rs, rowNum) -> new WindowCount(rs.getInt(1), rs.getTimestamp(2).toInstant()), ipHash);
        Integer count = row == null ? null : row.count();
        boolean limited = count != null && count > IpLoginRateLimiter.LIMIT;
        long effectiveBucket = row == null ? bucketEpoch : row.windowStartedAt().getEpochSecond();
        long retryAfter = Math.max(1, effectiveBucket + IpLoginRateLimiter.WINDOW_SECONDS - epoch);
        return new RateDecision(limited, retryAfter);
    }

    private record WindowCount(int count, Instant windowStartedAt) { }
    record RateDecision(boolean limited, long retryAfterSeconds) { }
}
