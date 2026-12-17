package com.notification.repository;

import com.notification.model.Notification;
import com.notification.model.NotificationStatus;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface NotificationRepository extends JpaRepository<Notification, Long> {

    Optional<Notification> findByIdAndTenantId(Long id, UUID tenantId);

    Page<Notification> findByStatusAndTenantId(
            NotificationStatus status, UUID tenantId, Pageable pageable);
}
