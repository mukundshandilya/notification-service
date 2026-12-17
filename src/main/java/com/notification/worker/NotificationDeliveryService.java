package com.notification.worker;

import com.notification.model.NotificationStatus;
import com.notification.provider.NotificationDeliveryCommand;
import com.notification.provider.NotificationProvider;
import com.notification.provider.PermanentProviderException;
import com.notification.provider.ProviderDeliveryResult;
import com.notification.provider.TransientProviderException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

@Service
public class NotificationDeliveryService {

    private static final Logger log = LoggerFactory.getLogger(NotificationDeliveryService.class);
    private static final Duration PROCESSING_LEASE = Duration.ofSeconds(60);
    private static final String UNEXPECTED_PROVIDER_ERROR =
            "Unexpected provider failure; inspect worker logs using the notification ID";

    private final NotificationDeliveryRepository repository;
    private final List<NotificationProvider> providers;
    private final Clock clock;
    private final RetryPolicy retryPolicy;
    private final NotificationDeadLetterService deadLetterService;

    public NotificationDeliveryService(
            NotificationDeliveryRepository repository,
            List<NotificationProvider> providers,
            Clock clock,
            RetryPolicy retryPolicy,
            NotificationDeadLetterService deadLetterService) {
        this.repository = repository;
        this.providers = providers;
        this.clock = clock;
        this.retryPolicy = retryPolicy;
        this.deadLetterService = deadLetterService;
    }

    public DeliveryProcessingResult processNotification(Long notificationId) {
        Instant now = clock.instant();
        var claim = repository.claim(notificationId, now, PROCESSING_LEASE);
        if (claim.isEmpty()) {
            return classifyCurrentState(notificationId, now);
        }

        ClaimedNotification notification = claim.get();
        NotificationProvider provider = providers.stream()
                .filter(candidate -> candidate.supports(notification.channel()))
                .findFirst()
                .orElse(null);

        if (provider == null) {
            boolean failed = repository.markFailed(
                    notification.id(),
                    notification.lockToken(),
                    "NO_PROVIDER",
                    "No configured provider supports the notification channel",
                    clock.instant());
            if (!failed) {
                throw new IllegalStateException("Notification delivery claim was lost before failure persistence");
            }
            return new DeliveryProcessingResult(DeliveryDisposition.FAILED, 0);
        }

        ProviderDeliveryResult providerResult;
        try {
            providerResult = provider.send(new NotificationDeliveryCommand(
                    notification.id(),
                    notification.channel(),
                    notification.recipient(),
                    notification.message(),
                    "notification:" + notification.id(),
                    notification.attemptCount()));
        } catch (PermanentProviderException exception) {
            boolean failed = repository.markFailed(
                    notification.id(),
                    notification.lockToken(),
                    exception.getErrorCode(),
                    exception.getSafeDetail(),
                    clock.instant());
            if (!failed) {
                throw new IllegalStateException("Notification delivery claim was lost before failure persistence");
            }
            return new DeliveryProcessingResult(DeliveryDisposition.FAILED, 0);
        } catch (TransientProviderException exception) {
            return scheduleRetry(notification, exception.getErrorCode(), exception.getSafeDetail());
        } catch (RuntimeException exception) {
            log.error("Unexpected provider failure for notification id={}, exceptionType={}",
                    notification.id(), exception.getClass().getSimpleName());
            return scheduleRetry(notification, "PROVIDER_UNEXPECTED", UNEXPECTED_PROVIDER_ERROR);
        }

        boolean sent = repository.markSent(
                notification.id(),
                notification.lockToken(),
                providerResult.providerMessageId(),
                providerResult.acceptedAt());
        if (!sent) {
            throw new IllegalStateException("Notification delivery claim was lost before success persistence");
        }
        return new DeliveryProcessingResult(DeliveryDisposition.SENT, 0);
    }

    private DeliveryProcessingResult scheduleRetry(
            ClaimedNotification notification,
            String errorCode,
            String safeDetail) {
        Instant now = clock.instant();
        if (retryPolicy.isExhausted(notification.attemptCount())) {
            boolean deadLettered = deadLetterService.markDeadLettered(
                    notification.id(),
                    notification.lockToken(),
                    notification.attemptCount(),
                    "RETRY_EXHAUSTED",
                    "Retry limit reached; last provider failure " + errorCode + ": " + safeDetail,
                    now);
            if (!deadLettered) {
                throw new IllegalStateException("Notification delivery claim was lost before dead-letter persistence");
            }
            log.warn("Notification delivery exhausted retries; notificationId={}, attempts={}",
                    notification.id(), notification.attemptCount());
            return new DeliveryProcessingResult(DeliveryDisposition.DEAD_LETTERED, 0);
        }

        Duration delay = retryPolicy.delayForAttempt(notification.attemptCount());
        boolean scheduled = repository.markRetryScheduled(
                notification.id(),
                notification.lockToken(),
                now.plus(delay),
                errorCode,
                safeDetail,
                now);
        if (!scheduled) {
            throw new IllegalStateException("Notification delivery claim was lost before retry persistence");
        }
        log.warn("Notification delivery retry scheduled; notificationId={}, attempt={}, delayMs={}",
                notification.id(), notification.attemptCount(), delay.toMillis());
        return new DeliveryProcessingResult(
                DeliveryDisposition.RETRY_SCHEDULED, Math.max(1, (long) Math.ceil(delay.toMillis() / 1000.0)));
    }

    private DeliveryProcessingResult classifyCurrentState(Long notificationId, Instant now) {
        return repository.findState(notificationId)
                .map(state -> {
                    if (state.status() == NotificationStatus.SENT
                            || state.status() == NotificationStatus.FAILED
                            || state.status() == NotificationStatus.DEAD_LETTERED) {
                        return new DeliveryProcessingResult(DeliveryDisposition.ALREADY_TERMINAL, 0);
                    }
                    if (state.status() == NotificationStatus.PROCESSING
                            && state.deliveryLeaseUntil() != null
                            && state.deliveryLeaseUntil().isAfter(now)) {
                        return new DeliveryProcessingResult(
                                DeliveryDisposition.ACTIVE_LEASE,
                                Math.max(1, Duration.between(now, state.deliveryLeaseUntil()).toSeconds()));
                    }
                    if (state.status() == NotificationStatus.RETRY_SCHEDULED
                            && state.nextAttemptAt() != null
                            && state.nextAttemptAt().isAfter(now)) {
                        return new DeliveryProcessingResult(
                                DeliveryDisposition.NOT_READY,
                                Math.max(1, Duration.between(now, state.nextAttemptAt()).toSeconds()));
                    }
                    return new DeliveryProcessingResult(DeliveryDisposition.NOT_READY, 5);
                })
                .orElseGet(() -> new DeliveryProcessingResult(DeliveryDisposition.NOT_FOUND, 30));
    }

}
