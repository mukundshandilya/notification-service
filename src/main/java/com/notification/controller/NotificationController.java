package com.notification.controller;

import com.notification.dto.NotificationRequest;
import com.notification.dto.NotificationResponse;
import com.notification.dto.PageResponse;
import com.notification.model.NotificationStatus;
import com.notification.service.NotificationCreationResult;
import com.notification.service.NotificationService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/notifications")
@Validated
public class NotificationController {

    private static final Logger log = LoggerFactory.getLogger(NotificationController.class);
    private static final int MAX_PAGE_SIZE = 100;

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
    public NotificationResponse getNotification(@PathVariable @Min(1) Long id) {
        log.info("Notification GET request id={}", id);
        return service.getNotification(id);
    }

    @GetMapping("/status")
    public PageResponse<NotificationResponse> getNotificationByStatus(
            @RequestParam NotificationStatus status,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(MAX_PAGE_SIZE) int size) {
        log.info("Notification GET request by status={}, page={}, size={}", status, page, size);
        return service.getNotificationByStatus(status, page, size);
    }
}
