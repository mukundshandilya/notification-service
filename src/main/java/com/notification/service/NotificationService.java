package com.notification.service;

import com.notification.dto.NotificationRequest;
import com.notification.dto.NotificationResponse;
import com.notification.dto.PageResponse;
import com.notification.exception.IdempotencyConflictException;
import com.notification.exception.InvalidIdempotencyKeyException;
import com.notification.exception.NotificationInsertException;
import com.notification.exception.NotificationNotFoundException;
import com.notification.mapper.NotificationMapper;
import com.notification.model.Notification;
import com.notification.model.NotificationStatus;
import com.notification.repository.NotificationRepository;
import com.notification.security.TenantContext;
import com.notification.outbox.OutboxEventRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
public class NotificationService {

    private static final Logger log = LoggerFactory.getLogger(NotificationService.class);
    private static final String CREATE_OPERATION = "CREATE_NOTIFICATION";
    private static final Duration IDEMPOTENCY_RETENTION = Duration.ofHours(24);

    private static final String CLAIM_IDEMPOTENCY_KEY = """
            INSERT INTO idempotency_record
                (tenant_id, operation, idempotency_key, request_hash, notification_id, created_at, expires_at)
            VALUES (?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT (tenant_id, operation, idempotency_key)
            DO UPDATE SET
                request_hash = EXCLUDED.request_hash,
                notification_id = EXCLUDED.notification_id,
                created_at = EXCLUDED.created_at,
                expires_at = EXCLUDED.expires_at
            WHERE idempotency_record.expires_at <= EXCLUDED.created_at
            RETURNING notification_id
            """;

    private static final String FIND_IDEMPOTENCY_RECORD = """
            SELECT request_hash, notification_id
            FROM idempotency_record
            WHERE tenant_id = ? AND operation = ? AND idempotency_key = ?
            """;

    private final NotificationRepository repository;
    private final JdbcTemplate jdbcTemplate;
    private final Clock clock;
    private final NotificationRequestHasher requestHasher;
    private final OutboxEventRepository outboxEventRepository;
    private final TenantContext tenantContext;
    private final TenantRateLimiter tenantRateLimiter;
    private final TenantQuotaService tenantQuotaService;

    public NotificationService(
            NotificationRepository repository,
            JdbcTemplate jdbcTemplate,
            Clock clock,
            NotificationRequestHasher requestHasher,
            OutboxEventRepository outboxEventRepository,
            TenantContext tenantContext,
            TenantRateLimiter tenantRateLimiter,
            TenantQuotaService tenantQuotaService) {
        this.repository = repository;
        this.jdbcTemplate = jdbcTemplate;
        this.clock = clock;
        this.requestHasher = requestHasher;
        this.outboxEventRepository = outboxEventRepository;
        this.tenantContext = tenantContext;
        this.tenantRateLimiter = tenantRateLimiter;
        this.tenantQuotaService = tenantQuotaService;
    }

    @Transactional
    public NotificationResponse createNotification(NotificationRequest request) {
        return createNotification(request, null).response();
    }

    @Transactional
    public NotificationCreationResult createNotification(
            NotificationRequest request, String idempotencyKey) {
        UUID tenantId = tenantContext.currentTenantId();
        tenantRateLimiter.consumeRequest(tenantId);
        String normalizedKey = normalizeIdempotencyKey(idempotencyKey);
        Notification candidate = persistNotification(request, tenantId);

        if (normalizedKey == null) {
            tenantQuotaService.reserveDailyNotification(tenantId);
            outboxEventRepository.enqueueNotificationCreated(candidate);
            return new NotificationCreationResult(
                    NotificationMapper.toNotificationResponseDTO(candidate), false, false);
        }

        Instant now = clock.instant();
        String requestHash = requestHasher.hash(request);
        List<Long> claimedNotificationIds = jdbcTemplate.query(
                CLAIM_IDEMPOTENCY_KEY,
                (resultSet, rowNumber) -> resultSet.getLong("notification_id"),
                tenantId,
                CREATE_OPERATION,
                normalizedKey,
                requestHash,
                candidate.getId(),
                Timestamp.from(now),
                Timestamp.from(now.plus(IDEMPOTENCY_RETENTION)));

        if (!claimedNotificationIds.isEmpty()) {
            tenantQuotaService.reserveDailyNotification(tenantId);
            outboxEventRepository.enqueueNotificationCreated(candidate);
            return new NotificationCreationResult(
                    NotificationMapper.toNotificationResponseDTO(candidate), false, true);
        }

        List<ExistingIdempotencyRecord> existingRecords = jdbcTemplate.query(
                FIND_IDEMPOTENCY_RECORD,
                (resultSet, rowNumber) -> new ExistingIdempotencyRecord(
                        resultSet.getString("request_hash"),
                        resultSet.getLong("notification_id")),
                tenantId,
                CREATE_OPERATION,
                normalizedKey);

        if (existingRecords.isEmpty()) {
            throw new IllegalStateException("Idempotency record disappeared during request processing");
        }

        ExistingIdempotencyRecord existing = existingRecords.get(0);
        if (!existing.requestHash().equals(requestHash)) {
            throw new IdempotencyConflictException(
                    "Idempotency key was already used with a different request payload");
        }

        repository.delete(candidate);
        repository.flush();

        Notification original = repository.findByIdAndTenantId(existing.notificationId(), tenantId)
                .orElseThrow(() -> new IllegalStateException(
                        "Idempotency record references a missing notification"));

        return new NotificationCreationResult(
                NotificationMapper.toNotificationResponseDTO(original), true, true);
    }

    private Notification persistNotification(NotificationRequest request, UUID tenantId) {
        try {
            log.info("Initiating notification persistence");
            Notification persisted = repository.saveAndFlush(
                    NotificationMapper.toNotificationModel(request, clock, tenantId));
            log.info("Notification persisted successfully, id={}", persisted.getId());
            return persisted;
        } catch (DataAccessException exception) {
            log.error("Failed to persist notification", exception);
            throw new NotificationInsertException("Notification insertion failed");
        }
    }

    private String normalizeIdempotencyKey(String idempotencyKey) {
        if (idempotencyKey == null) {
            return null;
        }

        String normalized = idempotencyKey.trim();
        if (normalized.isEmpty() || normalized.length() > 255
                || !normalized.matches("[!-~]+")) {
            throw new InvalidIdempotencyKeyException(
                    "Idempotency-Key must contain 1 to 255 visible ASCII characters");
        }
        return normalized;
    }

    public NotificationResponse getNotification(Long id) {
        UUID tenantId = tenantContext.currentTenantId();
        tenantRateLimiter.consumeRequest(tenantId);
        log.info("Fetching notification id={}", id);

        Optional<Notification> optionalEntity = repository.findByIdAndTenantId(id, tenantId);
        if (optionalEntity.isEmpty()) {
            throw new NotificationNotFoundException("Notification not found");
        }

        return NotificationMapper.toNotificationResponseDTO(optionalEntity.get());
    }

    public PageResponse<NotificationResponse> getNotificationByStatus(
            NotificationStatus status, int page, int size) {
        if (status == null) {
            throw new IllegalArgumentException("status is required");
        }
        if (page < 0 || size < 1 || size > 100) {
            throw new IllegalArgumentException("page must be non-negative and size must be between 1 and 100");
        }

        UUID tenantId = tenantContext.currentTenantId();
        tenantRateLimiter.consumeRequest(tenantId);
        // Controlled regression fixture: the id tie-breaker was accidentally removed.
        Sort stableOrder = Sort.by(Sort.Order.desc("createdAt"));
        Page<Notification> notifications = repository.findByStatusAndTenantId(
                status, tenantId, PageRequest.of(page, size, stableOrder));

        List<NotificationResponse> responses = notifications.getContent().stream()
                .map(NotificationMapper::toNotificationResponseDTO)
                .toList();

        log.info("Fetched page {} of {} notifications with status={}",
                notifications.getNumber(), notifications.getTotalPages(), status);
        return new PageResponse<>(
                responses,
                notifications.getNumber(),
                notifications.getSize(),
                notifications.getTotalElements(),
                notifications.getTotalPages(),
                notifications.isFirst(),
                notifications.isLast());
    }

    private record ExistingIdempotencyRecord(String requestHash, Long notificationId) {
    }
}
