package com.notification.worker;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.util.UUID;

@Component
@Profile("dlq-admin")
@ConditionalOnProperty(name = "notification.dlq.replay.enabled", havingValue = "true")
public class DeadLetterReplayCommand implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DeadLetterReplayCommand.class);

    private final DeadLetterReplayService replayService;
    private final String deadLetterId;
    private final String operatorId;
    private final String ticketReference;
    private final String targetQueueUrl;

    public DeadLetterReplayCommand(
            DeadLetterReplayService replayService,
            @Value("${notification.dlq.replay.id:}") String deadLetterId,
            @Value("${notification.dlq.replay.operator:}") String operatorId,
            @Value("${notification.dlq.replay.ticket:}") String ticketReference,
            @Value("${notification.dlq.replay.target-queue-url:}") String targetQueueUrl) {
        this.replayService = replayService;
        this.deadLetterId = deadLetterId;
        this.operatorId = operatorId;
        this.ticketReference = ticketReference;
        this.targetQueueUrl = targetQueueUrl;
    }

    @Override
    public void run(ApplicationArguments args) {
        UUID recordId = UUID.fromString(deadLetterId);
        replayService.replay(recordId, operatorId, ticketReference, targetQueueUrl);
        log.info("Dead-letter replay completed; recordId={}, operatorId={}, ticketReference={}",
                recordId, operatorId, ticketReference);
    }
}
