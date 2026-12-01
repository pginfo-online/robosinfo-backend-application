package com.ecommerce.marketplace.wms.controller;

import com.ecommerce.marketplace.common.dto.ApiResponse;
import com.ecommerce.marketplace.common.exception.BusinessRuleException;
import com.ecommerce.marketplace.common.exception.ResourceNotFoundException;
import com.ecommerce.marketplace.audit.service.AuditLogService;
import com.ecommerce.marketplace.identity.model.*;
import com.ecommerce.marketplace.identity.repository.RefreshTokenRepository;
import com.ecommerce.marketplace.identity.repository.UserRepository;
import com.ecommerce.marketplace.identity.security.UserPrincipal;
import com.ecommerce.marketplace.warehouse.repository.WarehouseRepository;
import com.ecommerce.marketplace.wms.security.CurrentStaffService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Admin-only: assign warehouse staff to the warehouse they operate. */
@RestController
@RequestMapping("/api/v1/admin")
@RequiredArgsConstructor
@PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN')")
@Tag(name = "Admin - Warehouse Staff")
public class AdminWarehouseStaffController {

    private final JdbcTemplate jdbc;
    private final WarehouseRepository warehouseRepository;
    private final UserRepository userRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final PasswordEncoder passwordEncoder;
    private final AuditLogService auditLogService;

    private static final String PWD_RULE = "^(?=.*[A-Za-z])(?=.*\\d).+$";

    public record CreateStaffRequest(
        @NotBlank(message = "Name is required") @Size(min = 2, max = 100, message = "Name must be 2-100 characters") String name,
        @NotBlank(message = "Email is required") @Email(message = "Valid email is required") @Size(max = 150) String email,
        @NotBlank(message = "Phone is required") @Pattern(regexp = "^\\+?\\d{8,15}$", message = "Phone must be 8-15 digits") String phone,
        @NotBlank(message = "Password is required") @Size(min = 8, max = 100, message = "Password must be 8-100 characters")
        @Pattern(regexp = PWD_RULE, message = "Password must contain a letter and a number") String password,
        @NotNull(message = "Warehouse is required") UUID warehouseId) {}
    public record PasswordRequest(
        @NotBlank(message = "Password is required") @Size(min = 8, max = 100, message = "Password must be 8-100 characters")
        @Pattern(regexp = PWD_RULE, message = "Password must contain a letter and a number") String password) {}

    public record AssignRequest(@NotNull(message = "Warehouse is required") UUID warehouseId) {}
    public record StaffRow(UUID userId, String name, String email, String phone) {}
    public record StaffAssignment(UUID userId, String name, String email, String phone, String status,
                                  UUID warehouseId, String warehouseName, String warehouseCode, Boolean warehouseActive) {}

    @GetMapping("/warehouse-staff")
    @Operation(summary = "All warehouse staff accounts with their warehouse assignment")
    public ResponseEntity<ApiResponse<List<StaffAssignment>>> list() {
        List<StaffAssignment> rows = jdbc.query("""
                SELECT u.id, u.name, u.email, u.phone, u.status, w.id, w.name, w.code, w.is_active
                FROM identity_schema.user_roles r
                JOIN identity_schema.users u ON u.id = r.user_id
                LEFT JOIN warehouse_schema.warehouses w ON r.resource_type = ? AND w.id = r.resource_id
                WHERE r.role = ? ORDER BY u.name, u.email
                """, (rs, i) -> new StaffAssignment(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4),
                    rs.getString(5), rs.getObject(6, UUID.class), rs.getString(7), rs.getString(8), (Boolean) rs.getObject(9)),
            CurrentStaffService.RESOURCE_TYPE, CurrentStaffService.ROLE);
        return ResponseEntity.ok(ApiResponse.success(rows));
    }

    @PostMapping("/warehouse-staff")
    @Transactional
    @Operation(summary = "Create a warehouse staff login, assigned to a warehouse")
    public ResponseEntity<ApiResponse<Map<String, UUID>>> create(@AuthenticationPrincipal UserPrincipal admin,
                                                                @Valid @RequestBody CreateStaffRequest req) {
        if (!warehouseRepository.existsById(req.warehouseId())) {
            throw new ResourceNotFoundException("Warehouse", req.warehouseId().toString());
        }
        String email = req.email().trim().toLowerCase();
        String phone = req.phone().trim();
        if (userRepository.existsByEmail(email)) throw new BusinessRuleException("Email is already registered", "EMAIL_EXISTS");
        if (userRepository.existsByPhone(phone)) throw new BusinessRuleException("Phone number is already registered", "PHONE_EXISTS");
        User user = User.builder().name(req.name().trim()).email(email).phone(phone).userType(UserType.WAREHOUSE)
            .status(UserStatus.ACTIVE).passwordHash(passwordEncoder.encode(req.password())).build();
        user.getRoles().add(UserRole.builder().user(user).role(CurrentStaffService.ROLE).grantedBy(admin.getId())
            .resourceType(CurrentStaffService.RESOURCE_TYPE).resourceId(req.warehouseId()).build());
        user = userRepository.save(user);
        auditLogService.record(admin.getId(), "ROLE_ADMIN", "CREATE_WAREHOUSE_STAFF", "USER", user.getId(),
            null, Map.of("email", email, "warehouseId", req.warehouseId().toString()), null);
        return ResponseEntity.ok(ApiResponse.success("Warehouse staff created", Map.of("userId", user.getId())));
    }

    @PutMapping("/warehouse-staff/{userId}/password")
    @Transactional
    @Operation(summary = "Set a warehouse staff member's password (signs them out everywhere)")
    public ResponseEntity<ApiResponse<Void>> setPassword(@AuthenticationPrincipal UserPrincipal admin,
                                                         @PathVariable UUID userId,
                                                         @Valid @RequestBody PasswordRequest req) {
        User user = userRepository.findById(userId).orElseThrow(() -> new ResourceNotFoundException("User", userId.toString()));
        boolean staff = user.getRoles().stream().anyMatch(r -> CurrentStaffService.ROLE.equals(r.getRole()));
        boolean adminAccount = user.getRoles().stream().anyMatch(r -> r.getRole().equals("ROLE_ADMIN") || r.getRole().equals("ROLE_SUPER_ADMIN"));
        if (!staff || adminAccount) {
            // only pure warehouse staff accounts; admin passwords are not reset here
            throw new ResourceNotFoundException("Warehouse staff", userId.toString());
        }
        user.setPasswordHash(passwordEncoder.encode(req.password()));
        userRepository.save(user);
        refreshTokenRepository.revokeAllByUserId(userId);
        auditLogService.record(admin.getId(), "ROLE_ADMIN", "RESET_WAREHOUSE_STAFF_PASSWORD", "USER", userId, null, null, null);
        return ResponseEntity.ok(ApiResponse.success("Password updated", null));
    }

    @PutMapping("/warehouse-staff/{userId}")
    @Transactional
    @Operation(summary = "Assign a ROLE_WAREHOUSE_STAFF user to a warehouse")
    public ResponseEntity<ApiResponse<Void>> assign(@AuthenticationPrincipal UserPrincipal admin,
                                                    @PathVariable UUID userId,
                                                    @Valid @RequestBody AssignRequest request) {
        if (!warehouseRepository.existsById(request.warehouseId())) {
            throw new ResourceNotFoundException("Warehouse", request.warehouseId().toString());
        }
        int updated = jdbc.update("""
                UPDATE identity_schema.user_roles SET resource_type = ?, resource_id = ?, granted_by = ?
                WHERE user_id = ? AND role = ?
                """, CurrentStaffService.RESOURCE_TYPE, request.warehouseId(), admin.getId(), userId, CurrentStaffService.ROLE);
        if (updated == 0) {
            throw new BusinessRuleException("User does not hold the warehouse staff role", "NOT_WAREHOUSE_STAFF");
        }
        return ResponseEntity.ok(ApiResponse.success("Staff assigned to warehouse", null));
    }

    @DeleteMapping("/warehouse-staff/{userId}")
    @Transactional
    @Operation(summary = "Remove a staff member's warehouse assignment")
    public ResponseEntity<ApiResponse<Void>> unassign(@PathVariable UUID userId) {
        jdbc.update("UPDATE identity_schema.user_roles SET resource_type = NULL, resource_id = NULL WHERE user_id = ? AND role = ?",
            userId, CurrentStaffService.ROLE);
        return ResponseEntity.ok(ApiResponse.success("Assignment removed", null));
    }

    @GetMapping("/warehouses/{warehouseId}/staff")
    @Operation(summary = "Staff assigned to a warehouse")
    public ResponseEntity<ApiResponse<List<StaffRow>>> staff(@PathVariable UUID warehouseId) {
        List<StaffRow> rows = jdbc.query("""
                SELECT u.id, u.name, u.email, u.phone FROM identity_schema.user_roles r
                JOIN identity_schema.users u ON u.id = r.user_id
                WHERE r.role = ? AND r.resource_type = ? AND r.resource_id = ? ORDER BY u.name
                """, (rs, i) -> new StaffRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4)),
            CurrentStaffService.ROLE, CurrentStaffService.RESOURCE_TYPE, warehouseId);
        return ResponseEntity.ok(ApiResponse.success(rows));
    }
}
