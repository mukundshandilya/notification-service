package com.notification.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "notification.retention.enabled", havingValue = "true", matchIfMissing = true)
public class RetentionSchedulingConfiguration {
}
