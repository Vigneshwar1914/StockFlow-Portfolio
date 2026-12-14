package com.stockflow.auth;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import java.time.Clock;

@Configuration
class AuthClockConfiguration {
    @Bean
    Clock stockFlowClock() { return Clock.systemUTC(); }
}
