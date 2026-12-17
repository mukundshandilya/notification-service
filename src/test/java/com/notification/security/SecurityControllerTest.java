package com.notification.security;

import com.notification.config.CorrelationFilter;
import com.notification.config.TimeConfiguration;
import com.notification.controller.NotificationController;
import com.notification.dto.NotificationResponse;
import com.notification.exception.GlobalExceptionHandler;
import com.notification.model.NotificationChannel;
import com.notification.model.NotificationStatus;
import com.notification.service.NotificationService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;

import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(NotificationController.class)
@TestPropertySource(properties = "notification.security.enabled=true")
@Import({
        SecurityConfiguration.class,
        SecurityProblemWriter.class,
        GlobalExceptionHandler.class,
        TimeConfiguration.class,
        CorrelationFilter.class
})
class SecurityControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private NotificationService notificationService;

    @Test
    void unauthenticatedRequestReturnsProblemDetails401() throws Exception {
        mockMvc.perform(get("/notifications/42"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"))
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.correlationId").exists());
    }

    @Test
    void readScopeCanAccessNotificationSummary() throws Exception {
        when(notificationService.getNotification(42L)).thenReturn(response());

        mockMvc.perform(get("/notifications/42").with(jwt()
                        .jwt(token -> token.claim("tenant_id",
                                "10000000-0000-0000-0000-000000000001"))
                        .authorities(new org.springframework.security.core.authority.SimpleGrantedAuthority(
                                "SCOPE_notifications.read"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(42))
                .andExpect(jsonPath("$.recipient").doesNotExist())
                .andExpect(jsonPath("$.message").doesNotExist());
    }

    @Test
    void wrongScopeReturnsProblemDetails403() throws Exception {
        mockMvc.perform(get("/notifications/42").with(jwt()
                        .authorities(new org.springframework.security.core.authority.SimpleGrantedAuthority(
                                "SCOPE_notifications.write"))))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("FORBIDDEN"))
                .andExpect(jsonPath("$.status").value(403));
    }

    @Test
    void writeEndpointRejectsReadOnlyScope() throws Exception {
        mockMvc.perform(post("/notifications")
                        .with(jwt().authorities(new org.springframework.security.core.authority.SimpleGrantedAuthority(
                                "SCOPE_notifications.read")))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"recipient":"user@example.com","message":"Hello"}
                                """))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }

    private NotificationResponse response() {
        NotificationResponse response = new NotificationResponse();
        response.setId(42L);
        response.setStatus(NotificationStatus.SENT);
        response.setChannel(NotificationChannel.EMAIL);
        response.setCreatedAt(Instant.parse("2026-12-17T10:00:00Z"));
        return response;
    }
}
