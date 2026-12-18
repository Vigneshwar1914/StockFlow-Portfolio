package com.stockflow.auth;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

@Configuration
@EnableScheduling
class AuthenticationSessionCleanupScheduler {
    private final AuthenticationSessionService sessions;

    AuthenticationSessionCleanupScheduler(AuthenticationSessionService sessions) {
        this.sessions = sessions;
    }

    @Scheduled(fixedDelay = 300_000, initialDelay = 300_000)
    void removeExpiredSessionsInBoundedBatches() {
        sessions.purgeExpiredBatch();
    }
}
