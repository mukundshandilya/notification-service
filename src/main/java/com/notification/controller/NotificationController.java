package com.notification.controller;

import com.notification.dto.NotificationRequest;
import com.notification.dto.NotificationResponse;
import com.notification.model.NotificationStatus;
import com.notification.service.NotificationCreationResult;
import com.notification.service.NotificationService;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/notifications")
public class NotificationController {

    private static final Logger log = LoggerFactory.getLogger(NotificationController.class);

    private final NotificationService service;

    public NotificationController(NotificationService service) {
        this.service = service;
    }

    @PostMapping
    public ResponseEntity<NotificationResponse> createNotification(
            @RequestBody @Valid NotificationRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        log.info("Notification POST request received");
        NotificationCreationResult result = service.createNotification(request, idempotencyKey);

        ResponseEntity.BodyBuilder response = ResponseEntity.ok();
        if (result.idempotencyApplied()) {
            response.header("Idempotency-Replayed", Boolean.toString(result.replayed()));
        }
        return response.body(result.response());
    }

    @GetMapping("/{id}")
    public NotificationResponse getNotification(@PathVariable Long id) {
        log.info("Notification GET request id={}", id);
        return service.getNotification(id);
    }

    @GetMapping("/status")
    public List<NotificationResponse> getNotificationByStatus(
            @RequestParam NotificationStatus status) {
        log.info("Notification GET request by status={}", status);
        return service.getNotificationByStatus(status);
    }
}
