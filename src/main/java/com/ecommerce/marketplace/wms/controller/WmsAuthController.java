package com.ecommerce.marketplace.wms.controller;

import com.ecommerce.marketplace.common.dto.ApiResponse;
import com.ecommerce.marketplace.common.exception.UnauthorizedException;
import com.ecommerce.marketplace.identity.dto.AuthResponse;
import com.ecommerce.marketplace.identity.dto.LoginRequest;
import com.ecommerce.marketplace.identity.dto.TokenRefreshRequest;
import com.ecommerce.marketplace.identity.dto.UserProfileResponse;
import com.ecommerce.marketplace.identity.model.User;
import com.ecommerce.marketplace.identity.model.UserRole;
import com.ecommerce.marketplace.identity.repository.UserRepository;
import com.ecommerce.marketplace.identity.security.UserPrincipal;
import com.ecommerce.marketplace.identity.service.AuthService;
import com.ecommerce.marketplace.wms.security.CurrentStaffService;
import com.ecommerce.marketplace.wms.security.CurrentStaffService.StaffAccessException;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/** Warehouse panel authentication: only ROLE_WAREHOUSE_STAFF accounts get a session. */
@RestController
@RequestMapping("/api/v1/wms/auth")
@RequiredArgsConstructor
@Tag(name = "Warehouse Panel Auth")
public class WmsAuthController {

    private final AuthService authService;
    private final UserRepository userRepository;
    private final CurrentStaffService staffService;

    public record WarehouseInfo(UUID id, String name, String code, String city) {}
    /** nextStep: NOT_ASSIGNED (no warehouse yet), WAREHOUSE_INACTIVE, or NONE (can operate). */
    public record Access(boolean canOperate, String nextStep) {}
    public record Session(String accessToken, String refreshToken, Long expiresInMs,
                          UserProfileResponse user, WarehouseInfo warehouse, Access access) {}

    @PostMapping("/login")
    public ResponseEntity<ApiResponse<Session>> login(@Valid @RequestBody LoginRequest request) {
        AuthResponse auth = authService.login(request);
        if (!isStaff(auth.getUser())) {
            authService.logout(auth.getRefreshToken());
            throw new StaffAccessException("This account is not warehouse staff", CurrentStaffService.NOT_WAREHOUSE_STAFF);
        }
        return ResponseEntity.ok(ApiResponse.success("Logged in", session(auth.getAccessToken(), auth.getRefreshToken(), auth.getExpiresInMs(), auth.getUser())));
    }

    @PostMapping("/refresh")
    public ResponseEntity<ApiResponse<Session>> refresh(@Valid @RequestBody TokenRefreshRequest request) {
        AuthResponse auth = authService.refreshToken(request);
        if (!isStaff(auth.getUser())) {
            authService.logout(auth.getRefreshToken());
            throw new UnauthorizedException(CurrentStaffService.NOT_WAREHOUSE_STAFF, "Account no longer holds the warehouse staff role");
        }
        return ResponseEntity.ok(ApiResponse.success("Token refreshed", session(auth.getAccessToken(), auth.getRefreshToken(), auth.getExpiresInMs(), auth.getUser())));
    }

    @PostMapping("/logout")
    public ResponseEntity<ApiResponse<Void>> logout(@RequestBody(required = false) Map<String, String> body) {
        authService.logout(body != null ? body.get("refreshToken") : null);
        return ResponseEntity.ok(ApiResponse.success("Logged out", null));
    }

    @GetMapping("/me")
    @PreAuthorize("hasRole('WAREHOUSE_STAFF')")
    @Transactional(readOnly = true)
    public ResponseEntity<ApiResponse<Session>> me(@AuthenticationPrincipal UserPrincipal principal) {
        User user = userRepository.findById(principal.getId())
            .orElseThrow(() -> new UnauthorizedException("USER_NOT_FOUND", "Account not found"));
        UserProfileResponse profile = UserProfileResponse.builder()
            .id(user.getId()).phone(user.getPhone()).email(user.getEmail()).name(user.getName())
            .userType(user.getUserType()).status(user.getStatus())
            .roles(user.getRoles().stream().map(UserRole::getRole).collect(Collectors.toSet()))
            .build();
        return ResponseEntity.ok(ApiResponse.success(session(null, null, null, profile)));
    }

    private Session session(String access, String refresh, Long expiresInMs, UserProfileResponse user) {
        var assignment = staffService.findAssignment(user.getId()).orElse(null);
        WarehouseInfo info = assignment == null ? null
            : new WarehouseInfo(assignment.warehouseId(), assignment.name(), assignment.code(), assignment.city());
        Access state = assignment == null ? new Access(false, "NOT_ASSIGNED")
            : !assignment.active() ? new Access(false, "WAREHOUSE_INACTIVE")
            : new Access(true, "NONE");
        return new Session(access, refresh, expiresInMs, user, info, state);
    }

    private static boolean isStaff(UserProfileResponse user) {
        return user != null && user.getRoles() != null && user.getRoles().contains(CurrentStaffService.ROLE);
    }
}
