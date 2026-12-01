package com.ecommerce.marketplace.admin.dto;

import com.ecommerce.marketplace.identity.model.UserStatus;
import com.ecommerce.marketplace.identity.model.UserType;
import lombok.*;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AdminUserSummaryResponse {
    private UUID id;
    private String name;
    private String email;
    private String phone;
    private UserType userType;
    private UserStatus status;
    private List<String> roles;
    private Instant createdAt;
}
