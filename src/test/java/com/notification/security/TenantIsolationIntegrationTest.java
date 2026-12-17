package com.notification.security;

import com.notification.dto.NotificationRequest;
import com.notification.dto.NotificationResponse;
import com.notification.dto.PageResponse;
import com.notification.exception.DailyQuotaExceededException;
import com.notification.exception.NotificationNotFoundException;
import com.notification.exception.RateLimitExceededException;
import com.notification.model.NotificationStatus;
import com.notification.service.NotificationCreationResult;
import com.notification.service.NotificationService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = "notification.security.enabled=true")
class TenantIsolationIntegrationTest {

    private static final UUID TENANT_A = UUID.fromString("10000000-0000-0000-0000-000000000001");
    private static final UUID TENANT_B = UUID.fromString("20000000-0000-0000-0000-000000000002");

    @Container
    static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
    }

    @Autowired
    private NotificationService notificationService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void setUp() {
        SecurityContextHolder.clearContext();
        jdbcTemplate.execute("""
                TRUNCATE TABLE dead_letter_audit, dead_letter_record, provider_delivery,
                    idempotency_record, outbox_event, notification,
                    tenant_rate_limit_bucket, tenant_usage_daily
                RESTART IDENTITY CASCADE
                """);
        insertTenant(TENANT_A, "Tenant A", 60, 1000);
        insertTenant(TENANT_B, "Tenant B", 60, 1000);
    }

    @AfterEach
    void clearAuthentication() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void notificationReadsAndIdempotencyAreIsolatedByTenant() {
        authenticate(TENANT_A);
        NotificationCreationResult tenantA = notificationService.createNotification(
                request("Tenant A message"), "shared-idempotency-key");

        authenticate(TENANT_B);
        NotificationCreationResult tenantB = notificationService.createNotification(
                request("Tenant A message"), "shared-idempotency-key");

        assertThat(tenantA.response().getId()).isNotEqualTo(tenantB.response().getId());
        assertThatThrownBy(() -> notificationService.getNotification(tenantA.response().getId()))
                .isInstanceOf(NotificationNotFoundException.class);

        PageResponse<NotificationResponse> tenantBPage =
                notificationService.getNotificationByStatus(NotificationStatus.PENDING, 0, 10);
        assertThat(tenantBPage.content()).extracting(NotificationResponse::getId)
                .containsExactly(tenantB.response().getId());

        authenticate(TENANT_A);
        PageResponse<NotificationResponse> tenantAPage =
                notificationService.getNotificationByStatus(NotificationStatus.PENDING, 0, 10);
        assertThat(tenantAPage.content()).extracting(NotificationResponse::getId)
                .containsExactly(tenantA.response().getId());

        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM idempotency_record WHERE tenant_id = ?",
                Integer.class, TENANT_A)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM idempotency_record WHERE tenant_id = ?",
                Integer.class, TENANT_B)).isEqualTo(1);
    }

    @Test
    void rateLimitIsDeterministicAndTenantSpecific() {
        jdbcTemplate.update("UPDATE tenant SET requests_per_minute = 1 WHERE id = ?", TENANT_A);
        authenticate(TENANT_A);

        notificationService.createNotification(request("first"));

        assertThatThrownBy(() -> notificationService.getNotificationByStatus(
                NotificationStatus.PENDING, 0, 10))
                .isInstanceOf(RateLimitExceededException.class)
                .satisfies(exception -> assertThat(
                        ((RateLimitExceededException) exception).getRetryAfterSeconds())
                        .isBetween(1L, 60L));

        authenticate(TENANT_B);
        assertThat(notificationService.createNotification(request("tenant B")).response().getId())
                .isNotNull();
    }

    @Test
    void idempotentReplayDoesNotConsumeDailyUsageQuota() {
        jdbcTemplate.update("UPDATE tenant SET daily_notification_quota = 1 WHERE id = ?", TENANT_A);
        authenticate(TENANT_A);

        NotificationCreationResult first = notificationService.createNotification(
                request("same payload"), "daily-quota-key");
        NotificationCreationResult replay = notificationService.createNotification(
                request("same payload"), "daily-quota-key");

        assertThat(replay.replayed()).isTrue();
        assertThat(replay.response().getId()).isEqualTo(first.response().getId());
        assertThat(jdbcTemplate.queryForObject(
                "SELECT notification_count FROM tenant_usage_daily WHERE tenant_id = ?",
                Integer.class, TENANT_A)).isEqualTo(1);

        assertThatThrownBy(() -> notificationService.createNotification(
                request("new unique payload"), "another-key"))
                .isInstanceOf(DailyQuotaExceededException.class);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT notification_count FROM tenant_usage_daily WHERE tenant_id = ?",
                Integer.class, TENANT_A)).isEqualTo(1);
    }

    private void insertTenant(UUID id, String name, int rateLimit, int dailyQuota) {
        jdbcTemplate.update("""
                INSERT INTO tenant (
                    id, name, status, requests_per_minute, daily_notification_quota,
                    created_at, updated_at
                )
                VALUES (?, ?, 'ACTIVE', ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                ON CONFLICT (id) DO UPDATE SET
                    name = EXCLUDED.name,
                    status = 'ACTIVE',
                    requests_per_minute = EXCLUDED.requests_per_minute,
                    daily_notification_quota = EXCLUDED.daily_notification_quota
                """, id, name, rateLimit, dailyQuota);
    }

    private void authenticate(UUID tenantId) {
        Instant now = Instant.now();
        Jwt jwt = Jwt.withTokenValue("integration-test-token")
                .header("alg", "none")
                .claim("tenant_id", tenantId.toString())
                .issuedAt(now)
                .expiresAt(now.plusSeconds(300))
                .build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(
                jwt,
                List.of(
                        new SimpleGrantedAuthority("SCOPE_notifications.read"),
                        new SimpleGrantedAuthority("SCOPE_notifications.write"))));
    }

    private NotificationRequest request(String message) {
        NotificationRequest request = new NotificationRequest();
        request.setRecipient("tenant@example.com");
        request.setMessage(message);
        return request;
    }
}
