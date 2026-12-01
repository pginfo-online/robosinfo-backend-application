package com.ecommerce.marketplace.seller.controller;

import com.ecommerce.marketplace.common.dto.ApiResponse;
import com.ecommerce.marketplace.common.exception.SellerAccessException;
import com.ecommerce.marketplace.common.exception.UnauthorizedException;
import com.ecommerce.marketplace.identity.dto.AuthResponse;
import com.ecommerce.marketplace.identity.dto.LoginRequest;
import com.ecommerce.marketplace.identity.dto.TokenRefreshRequest;
import com.ecommerce.marketplace.identity.dto.UserProfileResponse;
import com.ecommerce.marketplace.identity.model.RoleName;
import com.ecommerce.marketplace.identity.model.User;
import com.ecommerce.marketplace.identity.model.UserRole;
import com.ecommerce.marketplace.identity.repository.UserRepository;
import com.ecommerce.marketplace.identity.security.UserPrincipal;
import com.ecommerce.marketplace.identity.service.AuthService;
import com.ecommerce.marketplace.seller.dto.SellerAccessState;
import com.ecommerce.marketplace.seller.dto.SellerSessionResponse;
import com.ecommerce.marketplace.seller.model.Seller;
import com.ecommerce.marketplace.seller.repository.SellerRepository;
import com.ecommerce.marketplace.seller.service.SellerService;
import io.swagger.v3.oas.annotations.Operation;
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

/**
 * Seller panel authentication. Same credentials/tokens as /api/v1/auth, but only accounts holding
 * ROLE_SELLER get a session, and every response carries the server-computed gating state.
 */
@RestController
@RequestMapping("/api/v1/sellers/auth")
@RequiredArgsConstructor
@Tag(name = "Seller Authentication", description = "Login, refresh, logout and session info for the seller panel")
public class SellerAuthController {

    public static final String NOT_A_SELLER = "NOT_A_SELLER";

    private final AuthService authService;
    private final SellerRepository sellerRepository;
    private final SellerService sellerService;
    private final UserRepository userRepository;

    @PostMapping("/login")
    @Operation(summary = "Seller login with email or phone + password")
    public ResponseEntity<ApiResponse<SellerSessionResponse>> login(@Valid @RequestBody LoginRequest request) {
        AuthResponse auth = authService.login(request);
        if (!hasSellerRole(auth)) {
            authService.logout(auth.getRefreshToken()); // don't leave a usable session behind
            throw new SellerAccessException("This account is not registered as a seller", NOT_A_SELLER);
        }
        return ResponseEntity.ok(ApiResponse.success("Logged in", session(auth)));
    }

    @PostMapping("/refresh")
    @Operation(summary = "Rotate seller session tokens")
    public ResponseEntity<ApiResponse<SellerSessionResponse>> refresh(@Valid @RequestBody TokenRefreshRequest request) {
        AuthResponse auth = authService.refreshToken(request);
        if (!hasSellerRole(auth)) {
            authService.logout(auth.getRefreshToken());
            throw new UnauthorizedException(NOT_A_SELLER, "Account no longer holds the seller role");
        }
        return ResponseEntity.ok(ApiResponse.success("Token refreshed", session(auth)));
    }

    @PostMapping("/logout")
    @Operation(summary = "Revoke the seller refresh token")
    public ResponseEntity<ApiResponse<Void>> logout(@RequestBody(required = false) Map<String, String> body) {
        authService.logout(body != null ? body.get("refreshToken") : null);
        return ResponseEntity.ok(ApiResponse.success("Logged out", null));
    }

    @GetMapping("/me")
    @PreAuthorize("hasRole('SELLER')")
    @Transactional(readOnly = true)
    @Operation(summary = "Current seller session: user, seller profile and gating state")
    public ResponseEntity<ApiResponse<SellerSessionResponse>> me(@AuthenticationPrincipal UserPrincipal principal) {
        User user = userRepository.findById(principal.getId())
            .orElseThrow(() -> new UnauthorizedException("USER_NOT_FOUND", "Account not found"));
        UserProfileResponse profile = UserProfileResponse.builder()
            .id(user.getId()).phone(user.getPhone()).email(user.getEmail()).name(user.getName())
            .userType(user.getUserType()).status(user.getStatus())
            .roles(user.getRoles().stream().map(UserRole::getRole).collect(Collectors.toSet()))
            .build();
        return ResponseEntity.ok(ApiResponse.success(build(null, null, null, profile, user.getId())));
    }

    private SellerSessionResponse session(AuthResponse auth) {
        return build(auth.getAccessToken(), auth.getRefreshToken(), auth.getExpiresInMs(),
            auth.getUser(), auth.getUser().getId());
    }

    private SellerSessionResponse build(String access, String refresh, Long expiresInMs,
                                        UserProfileResponse user, UUID userId) {
        Seller seller = sellerRepository.findByUserId(userId).orElse(null);
        return SellerSessionResponse.builder()
            .accessToken(access)
            .refreshToken(refresh)
            .expiresInMs(expiresInMs)
            .user(user)
            .seller(seller != null ? sellerService.toSellerProfileResponse(seller) : null)
            .access(SellerAccessState.of(seller))
            .build();
    }

    private static boolean hasSellerRole(AuthResponse auth) {
        return auth.getUser() != null && auth.getUser().getRoles() != null
            && auth.getUser().getRoles().contains(RoleName.ROLE_SELLER.name());
    }
}
