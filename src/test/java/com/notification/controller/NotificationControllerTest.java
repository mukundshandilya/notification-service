package com.notification.controller;

import com.notification.dto.NotificationResponse;
import com.notification.exception.GlobalExceptionHandler;
import com.notification.exception.NotificationNotFoundException;
import com.notification.model.NotificationStatus;
import com.notification.service.NotificationService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(NotificationController.class)
@Import(GlobalExceptionHandler.class)
class NotificationControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private NotificationService notificationService;

    @Test
    void createNotificationReturnsCreatedResponse() throws Exception {
        NotificationResponse response = response(42L, NotificationStatus.PENDING);
        when(notificationService.createNotification(any())).thenReturn(response);

        mockMvc.perform(post("/notifications")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"recipient":"user@example.com","message":"Hello"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(42))
                .andExpect(jsonPath("$.recipient").value("user@example.com"))
                .andExpect(jsonPath("$.status").value("PENDING"));
    }

    @Test
    void createNotificationRejectsBlankRecipient() throws Exception {
        mockMvc.perform(post("/notifications")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"recipient":" ","message":"Hello"}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.recipient").exists());

        verifyNoInteractions(notificationService);
    }

    @Test
    void getNotificationReturnsNotFoundWhenServiceCannotFindRecord() throws Exception {
        when(notificationService.getNotification(404L))
                .thenThrow(new NotificationNotFoundException("Notification not found"));

        mockMvc.perform(get("/notifications/404"))
                .andExpect(status().isNotFound())
                .andExpect(content().string("Notification not found"));
    }

    @Test
    void getNotificationsByStatusReturnsMatchingResults() throws Exception {
        when(notificationService.getNotificationByStatus(NotificationStatus.PENDING))
                .thenReturn(List.of(response(42L, NotificationStatus.PENDING)));

        mockMvc.perform(get("/notifications/status").param("status", "PENDING"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(42))
                .andExpect(jsonPath("$[0].status").value("PENDING"));
    }

    private NotificationResponse response(Long id, NotificationStatus status) {
        NotificationResponse response = new NotificationResponse();
        response.setId(id);
        response.setRecipient("user@example.com");
        response.setMessage("Hello");
        response.setStatus(status);
        return response;
    }
}
