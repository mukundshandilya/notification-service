package com.notification.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "notification.retention.enabled", havingValue = "true", matchIfMissing = true)
public class PiiRetentionScheduler {

    private static final Logger log = LoggerFactory.getLogger(PiiRetentionScheduler.class);

    private final PiiRetentionService retentionService;

    public PiiRetentionScheduler(PiiRetentionService retentionService) {
        this.retentionService = retentionService;
    }

    @Scheduled(cron = "${notification.retention.cron:0 0 2 * * *}", zone = "UTC")
    public void purgeExpiredPayloads() {
        PiiRetentionService.RetentionResult result = retentionService.purgeExpiredPayloads();
        if (result.notificationsRedacted() > 0
                || result.deadLetterPayloadsPurged() > 0
                || result.rateLimitBucketsDeleted() > 0
                || result.usageBucketsDeleted() > 0) {
            log.info("Retention completed: notificationsRedacted={}, deadLetterPayloadsPurged={}, "
                            + "rateLimitBucketsDeleted={}, usageBucketsDeleted={}",
                    result.notificationsRedacted(),
                    result.deadLetterPayloadsPurged(),
                    result.rateLimitBucketsDeleted(),
                    result.usageBucketsDeleted());
        }
    }
}
