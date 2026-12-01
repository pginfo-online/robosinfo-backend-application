package com.ecommerce.marketplace.admin.controller;

import com.ecommerce.marketplace.admin.dto.AdminLoginRequest;
import com.ecommerce.marketplace.admin.dto.AdminLoginResponse;
import com.ecommerce.marketplace.audit.service.AuditLogService;
import com.ecommerce.marketplace.common.dto.ApiResponse;
import com.ecommerce.marketplace.common.exception.UnauthorizedException;
import com.ecommerce.marketplace.identity.dto.AuthResponse;
import com.ecommerce.marketplace.identity.dto.LoginRequest;
import com.ecommerce.marketplace.identity.dto.TokenRefreshRequest;
import com.ecommerce.marketplace.identity.model.RoleName;
import com.ecommerce.marketplace.identity.model.User;
import com.ecommerce.marketplace.identity.model.UserRole;
import com.ecommerce.marketplace.identity.model.UserStatus;
import com.ecommerce.marketplace.identity.repository.UserRepository;
import com.ecommerce.marketplace.identity.security.UserPrincipal;
import com.ecommerce.marketplace.identity.service.AuthService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@Slf4j
@RestController
@RequestMapping("/api/v1/admin/auth")
@RequiredArgsConstructor
@Tag(name = "Admin Authentication", description = "Endpoints for Admin Control Plane authentication")
public class AdminAuthController {

    private final AuthService authService;
    private final UserRepository userRepository;
    private final AuditLogService auditLogService;

    @PostMapping("/login")
    @Operation(summary = "Authenticate platform administrator")
    public ResponseEntity<ApiResponse<AdminLoginResponse>> login(@Valid @RequestBody AdminLoginRequest request) {
        LoginRequest loginRequest = new LoginRequest();
        loginRequest.setEmail(request.getEmail().trim().toLowerCase());
        loginRequest.setPassword(request.getPassword());

        AuthResponse authResponse = authService.login(loginRequest);

        if (authResponse.getUser() == null || authResponse.getUser().getRoles() == null) {
            throw new UnauthorizedException("ACCESS_DENIED", "Access denied: Missing role permissions");
        }

        boolean hasAdminRole = authResponse.getUser().getRoles().stream()
            .anyMatch(r -> RoleName.ROLE_ADMIN.name().equals(r) || RoleName.ROLE_SUPER_ADMIN.name().equals(r));

        if (!hasAdminRole) {
            throw new UnauthorizedException("ACCESS_DENIED", "Access denied: User account is not an administrator");
        }

        boolean isSuperAdmin = authResponse.getUser().getRoles().contains(RoleName.ROLE_SUPER_ADMIN.name());
        String primaryRole = isSuperAdmin ? "SUPER_ADMIN" : "OPS_ADMIN";
        List<String> roleList = authResponse.getUser().getRoles().stream().sorted().toList();

        AdminLoginResponse.AdminUserDto adminDto = AdminLoginResponse.AdminUserDto.builder()
            .id(authResponse.getUser().getId())
            .email(authResponse.getUser().getEmail())
            .fullName(authResponse.getUser().getName() != null ? authResponse.getUser().getName() : "Administrator")
            .role(primaryRole)
            .roles(roleList)
            .mfaEnabled(false)
            .build();

        AdminLoginResponse response = AdminLoginResponse.builder()
            .admin(adminDto)
            .accessToken(authResponse.getAccessToken())
            .refreshToken(authResponse.getRefreshToken())
            .requiresMfa(false)
            .build();

        auditLogService.record(
            authResponse.getUser().getId(),
            isSuperAdmin ? RoleName.ROLE_SUPER_ADMIN.name() : RoleName.ROLE_ADMIN.name(),
            "ADMIN_LOGIN",
            "USER",
            authResponse.getUser().getId(),
            null,
            Map.of("email", authResponse.getUser().getEmail(), "role", primaryRole),
            "Admin authenticated via control plane"
        );

        log.info("Admin successfully authenticated: {} with roles: {}", authResponse.getUser().getEmail(), roleList);
        return ResponseEntity.ok(ApiResponse.success("Admin authorized successfully", response));
    }

    @PostMapping("/refresh")
    @Operation(summary = "Refresh admin session token")
    public ResponseEntity<ApiResponse<AuthResponse>> refresh(@Valid @RequestBody TokenRefreshRequest request) {
        AuthResponse response = authService.refreshToken(request);
        if (response.getUser() == null || response.getUser().getRoles() == null) {
            throw new UnauthorizedException("ACCESS_DENIED", "Access denied: Missing role permissions");
        }
        boolean hasAdminRole = response.getUser().getRoles().stream()
            .anyMatch(r -> RoleName.ROLE_ADMIN.name().equals(r) || RoleName.ROLE_SUPER_ADMIN.name().equals(r));
        if (!hasAdminRole) {
            throw new UnauthorizedException("ACCESS_DENIED", "Access denied: Account no longer holds administrator role");
        }
        if (response.getUser().getStatus() != UserStatus.ACTIVE) {
            throw new UnauthorizedException("ACCOUNT_SUSPENDED", "Administrator account is not active");
        }
        return ResponseEntity.ok(ApiResponse.success("Token refreshed successfully", response));
    }

    @PostMapping("/logout")
    @Operation(summary = "Revoke admin refresh token and end session")
    public ResponseEntity<ApiResponse<Void>> logout(
            @AuthenticationPrincipal UserPrincipal principal,
            @RequestBody(required = false) Map<String, String> body) {
        String refreshToken = body != null ? body.get("refreshToken") : null;
        authService.logout(refreshToken);
        if (principal != null) {
            auditLogService.record(
                principal.getId(),
                "ROLE_ADMIN",
                "ADMIN_LOGOUT",
                "USER",
                principal.getId(),
                null,
                null,
                "Admin logged out"
            );
        }
        return ResponseEntity.ok(ApiResponse.success("Logged out successfully", null));
    }

    @GetMapping("/me")
    @Operation(summary = "Get current authenticated admin user profile")
    public ResponseEntity<ApiResponse<AdminLoginResponse.AdminUserDto>> getCurrentAdmin(
            @AuthenticationPrincipal UserPrincipal principal) {
        if (principal == null) {
            throw new UnauthorizedException("UNAUTHORIZED", "Not authenticated");
        }

        User user = userRepository.findById(principal.getId())
            .orElseThrow(() -> new UnauthorizedException("USER_NOT_FOUND", "Admin profile not found"));

        List<String> roleList = user.getRoles().stream()
            .map(UserRole::getRole)
            .sorted()
            .toList();

        boolean hasAdminRole = roleList.stream()
            .anyMatch(r -> RoleName.ROLE_ADMIN.name().equals(r) || RoleName.ROLE_SUPER_ADMIN.name().equals(r));
        if (!hasAdminRole) {
            throw new UnauthorizedException("ACCESS_DENIED", "Access denied: Account is not an administrator");
        }

        boolean isSuperAdmin = roleList.contains(RoleName.ROLE_SUPER_ADMIN.name());
        String primaryRole = isSuperAdmin ? "SUPER_ADMIN" : "OPS_ADMIN";

        AdminLoginResponse.AdminUserDto adminDto = AdminLoginResponse.AdminUserDto.builder()
            .id(user.getId())
            .email(user.getEmail())
            .fullName(user.getName())
            .role(primaryRole)
            .roles(roleList)
            .mfaEnabled(false)
            .build();

        return ResponseEntity.ok(ApiResponse.success(adminDto));
    }
}
