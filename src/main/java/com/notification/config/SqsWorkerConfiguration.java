package com.notification.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

@Configuration
@ConditionalOnProperty(name = "notification.worker.enabled", havingValue = "true")
public class SqsWorkerConfiguration {

    @Bean(name = "notificationWorkerExecutor")
    ThreadPoolTaskExecutor notificationWorkerExecutor(
            @Value("${notification.worker.concurrency:4}") int concurrency) {
        int boundedConcurrency = Math.max(1, concurrency);
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(boundedConcurrency);
        executor.setMaxPoolSize(boundedConcurrency);
        executor.setQueueCapacity(0);
        executor.setThreadNamePrefix("notification-worker-");
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(30);
        executor.initialize();
        return executor;
    }
}
