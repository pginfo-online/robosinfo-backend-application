package com.ecommerce.marketplace.admin.dto;

import jakarta.validation.constraints.*;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import lombok.*;

import java.util.List;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CreateAdminUserRequest {
    @NotBlank(message = "Name is required")
    @Size(min = 2, max = 100, message = "Name must be 2-100 characters")
    private String name;

    @NotBlank(message = "Email is required")
    @Email(message = "Valid email is required")
    @Size(max = 150, message = "Email must be at most 150 characters")
    private String email;

    @NotBlank(message = "Phone is required")
    @Size(min = 8, max = 15, message = "Phone must be between 8 and 15 characters")
    @Pattern(regexp = "^\\+?\\d{8,15}$", message = "Phone must contain digits only")
    private String phone;

    @NotBlank(message = "Password is required")
    @Size(min = 10, max = 100, message = "Password must be 10-100 characters")
    @Pattern(regexp = "^(?=.*[A-Za-z])(?=.*\\d).+$", message = "Password must contain at least one letter and one number")
    private String password;

    @NotEmpty(message = "At least one role is required")
    private List<String> roles;
}
