package com.ecommerce.marketplace.admin.dto;

import jakarta.validation.constraints.NotEmpty;
import lombok.*;

import java.util.List;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class UpdateUserRolesRequest {
    @NotEmpty(message = "At least one role is required")
    private List<String> roles;
}
