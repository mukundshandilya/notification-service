package com.notification.security;

import com.notification.exception.TenantAccessDeniedException;
import com.notification.repository.TenantRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;

import java.util.UUID;

@Component
public class TenantContext {

    private final TenantRepository tenantRepository;
    private final boolean securityEnabled;
    private final UUID localTenantId;

    public TenantContext(
            TenantRepository tenantRepository,
            @Value("${notification.security.enabled:true}") boolean securityEnabled,
            @Value("${notification.tenant.local-id:00000000-0000-0000-0000-000000000001}") UUID localTenantId) {
        this.tenantRepository = tenantRepository;
        this.securityEnabled = securityEnabled;
        this.localTenantId = localTenantId;
    }

    public UUID currentTenantId() {
        UUID tenantId;
        if (!securityEnabled) {
            tenantId = localTenantId;
        } else {
            Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
            if (!(authentication instanceof JwtAuthenticationToken jwtAuthentication)) {
                throw new TenantAccessDeniedException("Authenticated tenant identity is required");
            }
            String claim = jwtAuthentication.getToken().getClaimAsString("tenant_id");
            if (claim == null || claim.isBlank()) {
                throw new TenantAccessDeniedException("JWT is missing the tenant_id claim");
            }
            try {
                tenantId = UUID.fromString(claim);
            } catch (IllegalArgumentException exception) {
                throw new TenantAccessDeniedException("JWT tenant_id claim is invalid");
            }
        }

        if (!tenantRepository.isActive(tenantId)) {
            throw new TenantAccessDeniedException("Tenant is unknown or inactive");
        }
        return tenantId;
    }
}
