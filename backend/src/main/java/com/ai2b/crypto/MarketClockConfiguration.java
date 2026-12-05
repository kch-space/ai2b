package com.ai2b.crypto;

import java.time.Clock;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class MarketClockConfiguration {
    @Bean
    Clock marketClock() {
        return Clock.systemUTC();
    }
}
