package com.ecommerce.marketplace.identity.service;

import com.ecommerce.marketplace.common.exception.ResourceNotFoundException;
import com.ecommerce.marketplace.identity.dto.AddressRequest;
import com.ecommerce.marketplace.identity.dto.AddressResponse;
import com.ecommerce.marketplace.identity.dto.UserProfileResponse;
import com.ecommerce.marketplace.identity.model.User;
import com.ecommerce.marketplace.identity.model.UserAddress;
import com.ecommerce.marketplace.identity.model.UserRole;
import com.ecommerce.marketplace.identity.repository.UserAddressRepository;
import com.ecommerce.marketplace.identity.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class UserService {

    private final UserRepository userRepository;
    private final UserAddressRepository addressRepository;
    private final org.springframework.security.crypto.password.PasswordEncoder passwordEncoder;
    private final com.ecommerce.marketplace.identity.repository.RefreshTokenRepository refreshTokenRepository;

    /**
     * Sets or changes the caller's password. Accounts created by OTP have no password yet, so the current password is
     * only required when one exists. Revokes every refresh token so other sessions must sign in again.
     */
    @Transactional
    public void changePassword(UUID userId, String currentPassword, String newPassword) {
        User user = userRepository.findById(userId)
            .orElseThrow(() -> new ResourceNotFoundException("User", userId.toString()));
        if (newPassword == null || newPassword.length() < 8 || newPassword.length() > 100
                || !newPassword.matches(".*[A-Za-z].*") || !newPassword.matches(".*\\d.*")) {
            throw new com.ecommerce.marketplace.common.exception.BusinessRuleException(
                "Password must be 8-100 characters with a letter and a number", "WEAK_PASSWORD");
        }
        if (user.getPasswordHash() != null) {
            if (currentPassword == null || !passwordEncoder.matches(currentPassword, user.getPasswordHash())) {
                throw new com.ecommerce.marketplace.common.exception.BusinessRuleException("Current password is incorrect", "INVALID_CURRENT_PASSWORD");
            }
            if (passwordEncoder.matches(newPassword, user.getPasswordHash())) {
                throw new com.ecommerce.marketplace.common.exception.BusinessRuleException("New password must be different", "PASSWORD_UNCHANGED");
            }
        }
        user.setPasswordHash(passwordEncoder.encode(newPassword));
        userRepository.save(user);
        refreshTokenRepository.revokeAllByUserId(userId);
    }

    @Transactional(readOnly = true)
    public boolean hasPassword(UUID userId) {
        return userRepository.findById(userId).map(u -> u.getPasswordHash() != null).orElse(false);
    }

    @Transactional(readOnly = true)
    public UserProfileResponse getProfile(UUID userId) {
        User user = userRepository.findById(userId)
            .orElseThrow(() -> new ResourceNotFoundException("USER_NOT_FOUND", "User not found"));

        return toProfileResponse(user);
    }

    @Transactional
    public UserProfileResponse updateProfile(UUID userId, String name, String email) {
        User user = userRepository.findById(userId)
            .orElseThrow(() -> new ResourceNotFoundException("USER_NOT_FOUND", "User not found"));

        if (name != null && !name.isBlank()) {
            String n = name.trim();
            if (n.length() < 2 || n.length() > 100) {
                throw new com.ecommerce.marketplace.common.exception.BusinessRuleException("Name must be 2-100 characters", "INVALID_NAME");
            }
            user.setName(n);
        }
        if (email != null && !email.isBlank()) {
            String e = email.trim().toLowerCase();
            if (e.length() > 150 || !e.matches("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")) {
                throw new com.ecommerce.marketplace.common.exception.BusinessRuleException("Enter a valid email address", "INVALID_EMAIL");
            }
            if (!e.equalsIgnoreCase(user.getEmail()) && userRepository.existsByEmail(e)) {
                throw new com.ecommerce.marketplace.common.exception.BusinessRuleException("Email address is already registered", "EMAIL_ALREADY_EXISTS");
            }
            user.setEmail(e);
        }

        user = userRepository.save(user);
        return toProfileResponse(user);
    }

    @Transactional
    public void deleteAccount(UUID userId) {
        User user = userRepository.findById(userId)
            .orElseThrow(() -> new ResourceNotFoundException("USER_NOT_FOUND", "User not found"));
        user.setStatus(com.ecommerce.marketplace.identity.model.UserStatus.DELETED);
        user.setName("Deleted User");
        user.setEmail(null);
        userRepository.save(user);
    }

    @Transactional(readOnly = true)
    public List<AddressResponse> getUserAddresses(UUID userId) {
        return addressRepository.findByUserIdOrderByCreatedAtDesc(userId).stream()
            .map(this::toAddressResponse)
            .collect(Collectors.toList());
    }

    @Transactional
    public AddressResponse addAddress(UUID userId, AddressRequest request) {
        if (Boolean.TRUE.equals(request.getIsDefault())) {
            addressRepository.resetDefaultAddresses(userId);
        }

        UserAddress address = UserAddress.builder()
            .userId(userId)
            .label(request.getLabel())
            .line1(request.getLine1())
            .line2(request.getLine2())
            .city(request.getCity())
            .state(request.getState())
            .pincode(request.getPincode())
            .country(request.getCountry() != null ? request.getCountry() : "IN")
            .lat(request.getLat())
            .lng(request.getLng())
            .isDefault(Boolean.TRUE.equals(request.getIsDefault()))
            .build();

        address = addressRepository.save(address);
        return toAddressResponse(address);
    }

    @Transactional
    public AddressResponse updateAddress(UUID userId, UUID addressId, AddressRequest request) {
        UserAddress address = addressRepository.findByIdAndUserId(addressId, userId)
            .orElseThrow(() -> new ResourceNotFoundException("ADDRESS_NOT_FOUND", "Address not found"));

        if (Boolean.TRUE.equals(request.getIsDefault())) {
            addressRepository.resetDefaultAddresses(userId);
            address.setIsDefault(true);
        }

        address.setLabel(request.getLabel());
        address.setLine1(request.getLine1());
        address.setLine2(request.getLine2());
        address.setCity(request.getCity());
        address.setState(request.getState());
        address.setPincode(request.getPincode());
        if (request.getCountry() != null) {
            address.setCountry(request.getCountry());
        }
        address.setLat(request.getLat());
        address.setLng(request.getLng());

        address = addressRepository.save(address);
        return toAddressResponse(address);
    }

    @Transactional
    public void deleteAddress(UUID userId, UUID addressId) {
        UserAddress address = addressRepository.findByIdAndUserId(addressId, userId)
            .orElseThrow(() -> new ResourceNotFoundException("ADDRESS_NOT_FOUND", "Address not found"));
        addressRepository.delete(address);
    }

    private UserProfileResponse toProfileResponse(User user) {
        return UserProfileResponse.builder()
            .id(user.getId())
            .phone(user.getPhone())
            .email(user.getEmail())
            .name(user.getName())
            .userType(user.getUserType())
            .status(user.getStatus())
            .roles(user.getRoles().stream().map(UserRole::getRole).collect(Collectors.toSet()))
            .build();
    }

    private AddressResponse toAddressResponse(UserAddress address) {
        return AddressResponse.builder()
            .id(address.getId())
            .label(address.getLabel())
            .line1(address.getLine1())
            .line2(address.getLine2())
            .city(address.getCity())
            .state(address.getState())
            .pincode(address.getPincode())
            .country(address.getCountry())
            .lat(address.getLat())
            .lng(address.getLng())
            .isDefault(address.getIsDefault())
            .createdAt(address.getCreatedAt())
            .build();
    }
}
