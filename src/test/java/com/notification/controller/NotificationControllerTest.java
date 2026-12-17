package com.notification.controller;

import com.notification.config.CorrelationFilter;
import com.notification.config.TimeConfiguration;
import com.notification.security.SecurityConfiguration;
import com.notification.security.SecurityProblemWriter;
import com.notification.dto.NotificationResponse;
import com.notification.dto.PageResponse;
import com.notification.exception.GlobalExceptionHandler;
import com.notification.exception.IdempotencyConflictException;
import com.notification.exception.InvalidIdempotencyKeyException;
import com.notification.exception.NotificationNotFoundException;
import com.notification.exception.NotificationInsertException;
import com.notification.model.NotificationChannel;
import com.notification.model.NotificationStatus;
import com.notification.service.NotificationCreationResult;
import com.notification.service.NotificationService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.List;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(NotificationController.class)
@Import({GlobalExceptionHandler.class, TimeConfiguration.class, CorrelationFilter.class,
        SecurityConfiguration.class, SecurityProblemWriter.class})
class NotificationControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private NotificationService notificationService;

    @Test
    void createNotificationReturnsSummaryWithoutSensitivePayload() throws Exception {
        NotificationResponse response = response(42L, NotificationStatus.PENDING);
        when(notificationService.createNotification(any(), isNull()))
                .thenReturn(new NotificationCreationResult(response, false, false));

        mockMvc.perform(post("/notifications")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"recipient":"user@example.com","message":"Hello"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(42))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.recipient").doesNotExist())
                .andExpect(jsonPath("$.message").doesNotExist())
                .andExpect(header().doesNotExist("Idempotency-Replayed"));
    }

    @Test
    void firstIdempotentRequestReturnsReplayFalseHeader() throws Exception {
        when(notificationService.createNotification(any(), eq("request-123")))
                .thenReturn(new NotificationCreationResult(response(42L, NotificationStatus.PENDING), false, true));

        mockMvc.perform(post("/notifications")
                        .header("Idempotency-Key", "request-123")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"recipient":"user@example.com","message":"Hello"}
                                """))
                .andExpect(status().isOk())
                .andExpect(header().string("Idempotency-Replayed", "false"));
    }

    @Test
    void replayedIdempotentRequestReturnsReplayTrueHeader() throws Exception {
        when(notificationService.createNotification(any(), eq("request-123")))
                .thenReturn(new NotificationCreationResult(response(42L, NotificationStatus.PENDING), true, true));

        mockMvc.perform(post("/notifications")
                        .header("Idempotency-Key", "request-123")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"recipient":"user@example.com","message":"Hello"}
                                """))
                .andExpect(status().isOk())
                .andExpect(header().string("Idempotency-Replayed", "true"));
    }

    @Test
    void idempotencyConflictUsesProblemDetailsContract() throws Exception {
        when(notificationService.createNotification(any(), eq("request-123")))
                .thenThrow(new IdempotencyConflictException(
                        "Idempotency key was already used with a different request payload"));

        mockMvc.perform(post("/notifications")
                        .header("requestId", "req-123")
                        .header("Idempotency-Key", "request-123")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"recipient":"user@example.com","message":"Different"}
                                """))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value("about:blank"))
                .andExpect(jsonPath("$.title").value("Idempotency conflict"))
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_CONFLICT"))
                .andExpect(jsonPath("$.path").value("/notifications"))
                .andExpect(jsonPath("$.instance").value("/notifications"))
                .andExpect(jsonPath("$.correlationId").value("req-123"))
                .andExpect(jsonPath("$.timestamp").exists());
    }

    @Test
    void invalidIdempotencyKeyUsesProblemDetailsContract() throws Exception {
        when(notificationService.createNotification(any(), eq("bad key")))
                .thenThrow(new InvalidIdempotencyKeyException(
                        "Idempotency-Key must contain 1 to 255 visible ASCII characters"));

        mockMvc.perform(post("/notifications")
                        .header("Idempotency-Key", "bad key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"recipient":"user@example.com","message":"Hello"}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_IDEMPOTENCY_KEY"))
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.path").value("/notifications"));
    }

    @Test
    void validationErrorUsesProblemDetailsWithFieldErrors() throws Exception {
        mockMvc.perform(post("/notifications")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"recipient":" ","message":"Hello"}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.errors.recipient").isArray())
                .andExpect(jsonPath("$.correlationId").exists());

        verifyNoInteractions(notificationService);
    }

    @Test
    void getNotificationReturnsSummaryAndNotSensitivePayload() throws Exception {
        when(notificationService.getNotification(42L))
                .thenReturn(response(42L, NotificationStatus.SENT));

        mockMvc.perform(get("/notifications/42"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(42))
                .andExpect(jsonPath("$.status").value("SENT"))
                .andExpect(jsonPath("$.recipient").doesNotExist())
                .andExpect(jsonPath("$.message").doesNotExist());
    }

    @Test
    void getNotificationReturnsProblemDetailsWhenMissing() throws Exception {
        when(notificationService.getNotification(404L))
                .thenThrow(new NotificationNotFoundException("Notification not found"));

        mockMvc.perform(get("/notifications/404"))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("NOTIFICATION_NOT_FOUND"))
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.path").value("/notifications/404"));
    }

    @Test
    void statusEndpointReturnsPaginatedMetadataAndStableSummaryItems() throws Exception {
        PageResponse<NotificationResponse> page = new PageResponse<>(
                List.of(response(42L, NotificationStatus.PENDING)),
                0, 20, 1, 1, true, true);
        when(notificationService.getNotificationByStatus(NotificationStatus.PENDING, 0, 20))
                .thenReturn(page);

        mockMvc.perform(get("/notifications/status").param("status", "PENDING"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].id").value(42))
                .andExpect(jsonPath("$.content[0].status").value("PENDING"))
                .andExpect(jsonPath("$.content[0].recipient").doesNotExist())
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(20))
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.totalPages").value(1))
                .andExpect(jsonPath("$.first").value(true))
                .andExpect(jsonPath("$.last").value(true));
    }

    @Test
    void emptyStatusPageReturnsEmptyContentAndZeroTotals() throws Exception {
        when(notificationService.getNotificationByStatus(NotificationStatus.FAILED, 0, 20))
                .thenReturn(new PageResponse<>(List.of(), 0, 20, 0, 0, true, true));

        mockMvc.perform(get("/notifications/status").param("status", "FAILED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").isEmpty())
                .andExpect(jsonPath("$.totalElements").value(0))
                .andExpect(jsonPath("$.totalPages").value(0));
    }

    @Test
    void rejectsInvalidStatusFilterWithStableError() throws Exception {
        mockMvc.perform(get("/notifications/status").param("status", "UNKNOWN"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PARAMETER"))
                .andExpect(jsonPath("$.errors.status").exists());
    }

    @Test
    void rejectsPageAndSizeOutsideAllowedBounds() throws Exception {
        mockMvc.perform(get("/notifications/status")
                        .param("status", "PENDING")
                        .param("page", "-1"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.errors.page").exists());

        mockMvc.perform(get("/notifications/status")
                        .param("status", "PENDING")
                        .param("size", "101"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.errors.size").exists());
    }

    @Test
    void persistenceFailureUsesSafeServerProblemDetails() throws Exception {
        when(notificationService.createNotification(any(), isNull()))
                .thenThrow(new NotificationInsertException("database internal details"));

        mockMvc.perform(post("/notifications")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"recipient":"user@example.com","message":"Hello"}
                                """))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("NOTIFICATION_PERSISTENCE_FAILED"))
                .andExpect(jsonPath("$.detail").value("The notification could not be persisted."))
                .andExpect(content().string(org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString("database internal details"))));
    }

    @Test
    void missingStatusParameterUsesStableProblemDetails() throws Exception {
        mockMvc.perform(get("/notifications/status"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MISSING_PARAMETER"))
                .andExpect(jsonPath("$.errors.status").exists());
    }

    @Test
    void unexpectedServerErrorUsesSafeProblemDetailsWithoutInternalMessage() throws Exception {
        when(notificationService.getNotification(500L))
                .thenThrow(new IllegalStateException("database-password=do-not-expose"));

        mockMvc.perform(get("/notifications/500"))
                .andExpect(status().isInternalServerError())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
                .andExpect(jsonPath("$.status").value(500))
                .andExpect(jsonPath("$.detail").value("An unexpected error occurred."))
                .andExpect(content().string(org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString("database-password"))));
    }

    private NotificationResponse response(Long id, NotificationStatus status) {
        NotificationResponse response = new NotificationResponse();
        response.setId(id);
        response.setStatus(status);
        response.setChannel(NotificationChannel.EMAIL);
        response.setCreatedAt(Instant.parse("2026-12-17T10:00:00Z"));
        return response;
    }
}
