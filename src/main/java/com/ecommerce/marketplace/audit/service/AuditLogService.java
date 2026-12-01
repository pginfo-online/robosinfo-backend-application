package com.ecommerce.marketplace.audit.service;

import com.ecommerce.marketplace.audit.model.AuditLog;
import com.ecommerce.marketplace.audit.repository.AuditLogRepository;
import com.ecommerce.marketplace.config.CorrelationIdFilter;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class AuditLogService {

    private final AuditLogRepository auditLogRepository;
    private final ObjectMapper objectMapper;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void record(UUID actorId, String actorRole, String action,
                       String targetType, UUID targetId,
                       Object beforeState, Object afterState, String reason) {
        try {
            String correlationStr = MDC.get(CorrelationIdFilter.CORRELATION_ID_MDC_KEY);
            UUID correlationId = null;
            if (correlationStr != null && !correlationStr.isBlank()) {
                try {
                    correlationId = UUID.fromString(correlationStr);
                } catch (IllegalArgumentException ignored) {}
            }

            String ipAddress = null;
            String userAgent = null;
            var attrs = RequestContextHolder.getRequestAttributes();
            if (attrs instanceof ServletRequestAttributes servletAttrs) {
                HttpServletRequest req = servletAttrs.getRequest();
                String forwarded = req.getHeader("X-Forwarded-For");
                ipAddress = (forwarded != null && !forwarded.isBlank())
                    ? forwarded.split(",")[0].trim()
                    : req.getRemoteAddr();
                userAgent = req.getHeader("User-Agent");
            }

            AuditLog entry = AuditLog.builder()
                .actorId(actorId != null ? actorId : new UUID(0L, 0L))
                .actorRole(actorRole != null ? actorRole : "ROLE_ADMIN")
                .action(action)
                .targetType(targetType)
                .targetId(targetId != null ? targetId : new UUID(0L, 0L))
                .beforeState(serializeSafe(beforeState))
                .afterState(serializeSafe(afterState))
                .reason(reason)
                .ipAddress(ipAddress)
                .userAgent(userAgent)
                .correlationId(correlationId)
                .build();

            auditLogRepository.save(entry);
        } catch (Exception e) {
            log.warn("Failed to persist audit log for action {} on {} {}: {}", action, targetType, targetId, e.getMessage());
        }
    }

    private String serializeSafe(Object state) {
        if (state == null) {
            return null;
        }
        if (state instanceof String s) {
            return s;
        }
        try {
            return objectMapper.writeValueAsString(state);
        } catch (Exception e) {
            return null;
        }
    }
}
