package com.ecommerce.marketplace.seller.security;

import com.ecommerce.marketplace.common.exception.ResourceNotFoundException;
import com.ecommerce.marketplace.common.exception.SellerAccessException;
import com.ecommerce.marketplace.common.exception.UnauthorizedException;
import com.ecommerce.marketplace.identity.security.UserPrincipal;
import com.ecommerce.marketplace.seller.model.Seller;
import com.ecommerce.marketplace.seller.model.SellerStatus;
import com.ecommerce.marketplace.seller.repository.SellerRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;
import java.util.UUID;

/**
 * Single place that resolves "the seller making this request" from the security context.
 * Seller identity is never taken from request params, paths or bodies.
 */
@Component
@RequiredArgsConstructor
public class CurrentSellerService {

    public static final String SELLER_NOT_VERIFIED = "SELLER_NOT_VERIFIED";
    public static final String SELLER_SUSPENDED = "SELLER_SUSPENDED";
    public static final String SELLER_REJECTED = "SELLER_REJECTED";

    private final SellerRepository sellerRepository;

    public static boolean isAdmin(UserPrincipal principal) {
        return hasAuthority(principal, "ROLE_ADMIN") || hasAuthority(principal, "ROLE_SUPER_ADMIN");
    }

    public static boolean isSeller(UserPrincipal principal) {
        return hasAuthority(principal, "ROLE_SELLER");
    }

    public static boolean hasAuthority(UserPrincipal principal, String authority) {
        return principal != null && principal.getAuthorities().stream()
            .anyMatch(a -> authority.equals(a.getAuthority()));
    }

    @Transactional(readOnly = true)
    public Optional<Seller> find(UserPrincipal principal) {
        if (principal == null) return Optional.empty();
        return sellerRepository.findByUserId(principal.getId());
    }

    /** The caller's seller profile, any status. 404 if the user has no seller profile. */
    @Transactional(readOnly = true)
    public Seller require(UserPrincipal principal) {
        if (principal == null) {
            throw new UnauthorizedException("UNAUTHORIZED", "Authentication required");
        }
        return sellerRepository.findByUserId(principal.getId())
            .orElseThrow(() -> new ResourceNotFoundException("No seller profile for this account"));
    }

    public UUID requireId(UserPrincipal principal) {
        return require(principal).getId();
    }

    /** The caller's seller profile, which must be VERIFIED. Used for every operational write. */
    @Transactional(readOnly = true)
    public Seller requireActive(UserPrincipal principal) {
        Seller seller = require(principal);
        assertActive(seller);
        return seller;
    }

    public UUID requireActiveId(UserPrincipal principal) {
        return requireActive(principal).getId();
    }

    public static void assertActive(Seller seller) {
        SellerStatus status = seller.getStatus();
        if (status == SellerStatus.VERIFIED) return;
        switch (status) {
            case SUSPENDED -> throw new SellerAccessException(
                "Your seller account is suspended. Contact support.", SELLER_SUSPENDED);
            case REJECTED -> throw new SellerAccessException(
                "Your seller application was rejected. Update your details and resubmit.", SELLER_REJECTED);
            default -> throw new SellerAccessException(
                "Your seller account is not verified yet.", SELLER_NOT_VERIFIED);
        }
    }
}
