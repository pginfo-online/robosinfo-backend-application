package com.ecommerce.marketplace.wms.security;

import com.ecommerce.marketplace.common.exception.MarketplaceException;
import com.ecommerce.marketplace.common.exception.UnauthorizedException;
import com.ecommerce.marketplace.identity.security.UserPrincipal;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Resolves the warehouse a staff member works in from the security context and the database.
 * Scoping lives on the staff member's ROLE_WAREHOUSE_STAFF row in identity_schema.user_roles
 * (resource_type = 'WAREHOUSE', resource_id = warehouse id). A warehouse id from the client is never trusted.
 */
@Service
@RequiredArgsConstructor
public class CurrentStaffService {

    public static final String ROLE = "ROLE_WAREHOUSE_STAFF";
    public static final String RESOURCE_TYPE = "WAREHOUSE";
    public static final String NOT_WAREHOUSE_STAFF = "NOT_WAREHOUSE_STAFF";
    public static final String WAREHOUSE_NOT_ASSIGNED = "WAREHOUSE_NOT_ASSIGNED";
    public static final String WAREHOUSE_INACTIVE = "WAREHOUSE_INACTIVE";

    private final JdbcTemplate jdbc;

    public record Assignment(UUID warehouseId, String name, String code, String city, boolean active) {}

    public static class StaffAccessException extends MarketplaceException {
        public StaffAccessException(String message, String errorCode) {
            super(message, errorCode, HttpStatus.FORBIDDEN);
        }
    }

    public static boolean isStaff(UserPrincipal principal) {
        return principal != null && principal.getAuthorities().stream().anyMatch(a -> ROLE.equals(a.getAuthority()));
    }

    public Optional<Assignment> findAssignment(UUID userId) {
        List<Assignment> rows = jdbc.query("""
                SELECT w.id, w.name, w.code, w.city, w.is_active
                FROM identity_schema.user_roles r
                JOIN warehouse_schema.warehouses w ON w.id = r.resource_id
                WHERE r.user_id = ? AND r.role = ? AND r.resource_type = ?
                ORDER BY r.granted_at DESC LIMIT 1
                """,
            (rs, i) -> new Assignment(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getBoolean(5)),
            userId, ROLE, RESOURCE_TYPE);
        return rows.stream().findFirst();
    }

    /** The caller's warehouse id; 401/403 when the caller isn't assigned staff of an active warehouse. */
    public UUID requireWarehouseId(UserPrincipal principal) {
        if (principal == null) throw new UnauthorizedException("UNAUTHORIZED", "Authentication required");
        if (!isStaff(principal)) throw new StaffAccessException("Warehouse staff only", NOT_WAREHOUSE_STAFF);
        Assignment a = findAssignment(principal.getId())
            .orElseThrow(() -> new StaffAccessException("You are not assigned to a warehouse yet", WAREHOUSE_NOT_ASSIGNED));
        if (!a.active()) throw new StaffAccessException("Your warehouse is inactive", WAREHOUSE_INACTIVE);
        return a.warehouseId();
    }
}
