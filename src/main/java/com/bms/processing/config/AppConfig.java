package com.bms.processing.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.time.Clock;

@Configuration
@EnableScheduling
public class AppConfig {

    /** Injected wherever time-dependent rules need to be testable. */
    @Bean
    public Clock clock() {
        return Clock.systemDefaultZone();
    }
}
