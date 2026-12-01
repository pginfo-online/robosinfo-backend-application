package com.ecommerce.marketplace.identity.initializer;

import com.ecommerce.marketplace.identity.model.RoleName;
import com.ecommerce.marketplace.identity.model.User;
import com.ecommerce.marketplace.identity.model.UserStatus;
import com.ecommerce.marketplace.identity.model.UserType;
import com.ecommerce.marketplace.identity.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Repeatable, environment-driven administrator seeding runner.
 *
 * Disabled by default unless app.admin.seed.enabled=true and both
 * ADMIN_SEED_EMAIL and ADMIN_SEED_PASSWORD are explicitly supplied.
 * Never overwrites an existing user's password and defaults to ROLE_ADMIN
 * (never implicitly granting ROLE_SUPER_ADMIN unless explicitly requested).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AdminUserInitializer implements ApplicationRunner {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;

    @Value("${app.admin.seed.enabled:false}")
    private boolean seedEnabled;

    @Value("${app.admin.seed.email:}")
    private String adminEmail;

    @Value("${app.admin.seed.password:}")
    private String adminPassword;

    @Value("${app.admin.seed.phone:0000000000}")
    private String adminPhone;

    @Value("${app.admin.seed.name:Platform Administrator}")
    private String adminName;

    @Value("${app.admin.seed.role:ROLE_ADMIN}")
    private String adminRole;

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        if (!seedEnabled) {
            log.debug("Admin seeding is disabled (app.admin.seed.enabled=false). Skipping.");
            return;
        }

        if (adminEmail == null || adminEmail.isBlank() || adminPassword == null || adminPassword.isBlank()) {
            log.warn("Admin seeding is enabled but ADMIN_SEED_EMAIL or ADMIN_SEED_PASSWORD is missing. Skipping.");
            return;
        }

        if (adminPassword.length() < 12) {
            log.warn("Admin seed password does not meet minimum length (12 characters). Skipping.");
            return;
        }

        String normalizedEmail = adminEmail.trim().toLowerCase();
        RoleName intendedRole = RoleName.ROLE_SUPER_ADMIN.name().equalsIgnoreCase(adminRole)
            ? RoleName.ROLE_SUPER_ADMIN
            : RoleName.ROLE_ADMIN;

        userRepository.findByEmail(normalizedEmail).ifPresentOrElse(
            existing -> log.info("Seeded admin account already exists for {} — preserving existing password and roles.", normalizedEmail),
            () -> {
                if (userRepository.existsByPhone(adminPhone)) {
                    log.warn("Cannot initialize admin account: phone {} is already registered under a different email", adminPhone);
                    return;
                }
                User admin = User.builder()
                    .name(adminName)
                    .email(normalizedEmail)
                    .phone(adminPhone)
                    .userType(UserType.ADMIN)
                    .status(UserStatus.ACTIVE)
                    .passwordHash(passwordEncoder.encode(adminPassword))
                    .build();
                admin.addRole(RoleName.ROLE_ADMIN);
                if (intendedRole == RoleName.ROLE_SUPER_ADMIN) {
                    admin.addRole(RoleName.ROLE_SUPER_ADMIN);
                }
                userRepository.save(admin);
                log.info("Initialized administrator account for {} with role {}", normalizedEmail, intendedRole);
            }
        );
    }
}
