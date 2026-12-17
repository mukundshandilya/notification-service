package com.notification.worker;

import com.notification.outbox.OutboxEventRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;

@Component
@ConditionalOnExpression("'\u0024{notification.worker.enabled:false}' == 'true' and '\u0024{notification.outbox.publisher.enabled:false}' == 'true'")
public class NotificationRetryScheduler {

    private static final Logger log = LoggerFactory.getLogger(NotificationRetryScheduler.class);

    private final OutboxEventRepository outboxRepository;
    private final Clock clock;
    private final int batchSize;

    public NotificationRetryScheduler(
            OutboxEventRepository outboxRepository,
            Clock clock,
            @Value("\u0024{notification.retry.scheduler-batch-size:100}") int batchSize) {
        this.outboxRepository = outboxRepository;
        this.clock = clock;
        this.batchSize = Math.max(1, batchSize);
    }

    @Scheduled(fixedDelayString = "\u0024{notification.retry.scheduler-delay-ms:1000}")
    public void enqueueDueRetries() {
        int enqueued = outboxRepository.enqueueDueRetries(clock.instant(), batchSize);
        if (enqueued > 0) {
            log.info("Enqueued due notification retries; count={}", enqueued);
        }
    }
}
