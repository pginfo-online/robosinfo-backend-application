package com.ecommerce.marketplace.admin.service;

import com.ecommerce.marketplace.admin.dto.*;
import com.ecommerce.marketplace.admin.model.PlatformSettings;
import com.ecommerce.marketplace.admin.repository.PlatformSettingsRepository;
import com.ecommerce.marketplace.audit.model.AuditLog;
import com.ecommerce.marketplace.audit.repository.AuditLogRepository;
import com.ecommerce.marketplace.audit.service.AuditLogService;
import com.ecommerce.marketplace.catalog.model.Product;
import com.ecommerce.marketplace.catalog.repository.ProductRepository;
import com.ecommerce.marketplace.common.dto.PageResponse;
import com.ecommerce.marketplace.common.exception.BusinessRuleException;
import com.ecommerce.marketplace.common.exception.ForbiddenException;
import com.ecommerce.marketplace.common.exception.ResourceNotFoundException;
import com.ecommerce.marketplace.finance.model.SellerSettlement;
import com.ecommerce.marketplace.finance.repository.SellerSettlementRepository;
import com.ecommerce.marketplace.identity.model.*;
import com.ecommerce.marketplace.identity.repository.UserRepository;
import com.ecommerce.marketplace.order.model.Order;
import com.ecommerce.marketplace.order.repository.OrderRepository;
import com.ecommerce.marketplace.payment.model.PaymentIntent;
import com.ecommerce.marketplace.payment.repository.PaymentIntentRepository;
import com.ecommerce.marketplace.seller.model.Seller;
import com.ecommerce.marketplace.seller.repository.SellerRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.core.env.Environment;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.sql.DataSource;
import java.lang.management.ManagementFactory;
import java.sql.Connection;
import java.time.Instant;
import java.util.*;

@Service
@RequiredArgsConstructor
public class AdminGovernanceService {

    private static final String DEFAULT_SETTING_KEY = "DEFAULT";
    private static final Set<String> ADMIN_PANEL_ROLES = Set.of(
        RoleName.ROLE_ADMIN.name(),
        RoleName.ROLE_SUPER_ADMIN.name(),
        RoleName.ROLE_WAREHOUSE_STAFF.name()
    );

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final AuditLogRepository auditLogRepository;
    private final AuditLogService auditLogService;
    private final PlatformSettingsRepository settingsRepository;
    private final AdminService adminService;
    private final Environment environment;
    private final DataSource dataSource;
    private final Optional<RedisConnectionFactory> redisConnectionFactory;
    private final OrderRepository orderRepository;
    private final SellerRepository sellerRepository;
    private final ProductRepository productRepository;
    private final PaymentIntentRepository paymentIntentRepository;
    private final SellerSettlementRepository settlementRepository;

    // ── Admin & Staff User Management ───────────────────────────────────────
    @Transactional(readOnly = true)
    public PageResponse<AdminUserSummaryResponse> getAdminUsers(Pageable pageable) {
        Page<User> page = userRepository.findByRolesIn(ADMIN_PANEL_ROLES, pageable);
        List<AdminUserSummaryResponse> list = page.getContent().stream().map(this::toUserSummary).toList();
        return new PageResponse<>(list, page.getTotalElements(), null, page.hasNext());
    }

    @Transactional
    public AdminUserSummaryResponse createAdminUser(UUID actorId, CreateAdminUserRequest req) {
        String email = req.getEmail().trim().toLowerCase();
        String phone = req.getPhone().trim();
        if (userRepository.existsByEmail(email)) {
            throw new BusinessRuleException("Email is already registered", "EMAIL_EXISTS");
        }
        if (userRepository.existsByPhone(phone)) {
            throw new BusinessRuleException("Phone number is already registered", "PHONE_EXISTS");
        }

        Set<RoleName> validatedRoles = parseValidatedRoles(req.getRoles());
        UserType userType = validatedRoles.contains(RoleName.ROLE_ADMIN) || validatedRoles.contains(RoleName.ROLE_SUPER_ADMIN)
            ? UserType.ADMIN
            : UserType.WAREHOUSE;

        User user = User.builder()
            .name(req.getName().trim())
            .email(email)
            .phone(phone)
            .userType(userType)
            .status(UserStatus.ACTIVE)
            .passwordHash(passwordEncoder.encode(req.getPassword()))
            .build();

        for (RoleName rn : validatedRoles) {
            user.getRoles().add(UserRole.builder()
                .user(user)
                .role(rn.name())
                .grantedBy(actorId)
                .build());
        }

        user = userRepository.save(user);
        auditLogService.record(actorId, "ROLE_SUPER_ADMIN", "CREATE_ADMIN_USER", "USER", user.getId(),
            null, Map.of("email", email, "roles", validatedRoles.stream().map(Enum::name).toList()), null);
        return toUserSummary(user);
    }

    @Transactional
    public AdminUserSummaryResponse updateUserStatus(UUID actorId, UUID targetUserId, UserStatus status) {
        if (actorId.equals(targetUserId) && status != UserStatus.ACTIVE) {
            throw new BusinessRuleException("Administrators cannot suspend or deactivate their own account", "SELF_LOCKOUT_PREVENTED");
        }
        User user = userRepository.findById(targetUserId)
            .orElseThrow(() -> new ResourceNotFoundException("User", targetUserId.toString()));
        String before = user.getStatus().name();
        user.setStatus(status);
        user = userRepository.save(user);
        auditLogService.record(actorId, "ROLE_ADMIN", "UPDATE_ADMIN_USER_STATUS", "USER", targetUserId,
            Map.of("status", before), Map.of("status", status.name()), null);
        return toUserSummary(user);
    }

    @Transactional
    public AdminUserSummaryResponse updateUserRoles(UUID actorId, UUID targetUserId, List<String> rawRoles) {
        Set<RoleName> nextRoles = parseValidatedRoles(rawRoles);
        if (actorId.equals(targetUserId) && !nextRoles.contains(RoleName.ROLE_SUPER_ADMIN)) {
            throw new ForbiddenException("Super admins cannot remove their own ROLE_SUPER_ADMIN privilege");
        }

        User user = userRepository.findById(targetUserId)
            .orElseThrow(() -> new ResourceNotFoundException("User", targetUserId.toString()));
        List<String> beforeRoles = user.getRoles().stream().map(UserRole::getRole).sorted().toList();

        // keep a warehouse staff member's warehouse assignment (stored on the role row) across role edits
        UserRole staffRole = user.getRoles().stream()
            .filter(r -> RoleName.ROLE_WAREHOUSE_STAFF.name().equals(r.getRole())).findFirst().orElse(null);
        String keptType = staffRole != null ? staffRole.getResourceType() : null;
        UUID keptResource = staffRole != null ? staffRole.getResourceId() : null;
        user.getRoles().clear();
        userRepository.saveAndFlush(user); // delete old rows first so UNIQUE(user_id, role, resource_id) can't collide
        for (RoleName rn : nextRoles) {
            boolean staff = rn == RoleName.ROLE_WAREHOUSE_STAFF;
            user.getRoles().add(UserRole.builder()
                .user(user)
                .role(rn.name())
                .resourceType(staff ? keptType : null)
                .resourceId(staff ? keptResource : null)
                .grantedBy(actorId)
                .build());
        }
        user = userRepository.save(user);

        List<String> afterRoles = user.getRoles().stream().map(UserRole::getRole).sorted().toList();
        auditLogService.record(actorId, "ROLE_SUPER_ADMIN", "UPDATE_USER_ROLES", "USER", targetUserId,
            Map.of("roles", beforeRoles), Map.of("roles", afterRoles), null);
        return toUserSummary(user);
    }

    private Set<RoleName> parseValidatedRoles(List<String> rawRoles) {
        Set<RoleName> roles = new LinkedHashSet<>();
        for (String r : rawRoles) {
            if (r == null || r.isBlank()) {
                continue;
            }
            try {
                roles.add(RoleName.valueOf(r.trim().toUpperCase()));
            } catch (IllegalArgumentException e) {
                throw new BusinessRuleException("Unknown role: " + r, "INVALID_ROLE");
            }
        }
        if (roles.isEmpty()) {
            throw new BusinessRuleException("At least one valid role is required", "INVALID_ROLE");
        }
        return roles;
    }

    private AdminUserSummaryResponse toUserSummary(User u) {
        return AdminUserSummaryResponse.builder()
            .id(u.getId())
            .name(u.getName())
            .email(u.getEmail())
            .phone(u.getPhone())
            .userType(u.getUserType())
            .status(u.getStatus())
            .roles(u.getRoles().stream().map(UserRole::getRole).sorted().toList())
            .createdAt(u.getCreatedAt())
            .build();
    }

    // ── Audit Logs ──────────────────────────────────────────────────────────
    @Transactional(readOnly = true)
    public PageResponse<AdminAuditLogResponse> searchAuditLogs(
            String action, String targetType, UUID actorId, Instant from, Instant to, Pageable pageable) {
        String a = (action == null || action.isBlank()) ? null : action.trim();
        String t = (targetType == null || targetType.isBlank()) ? null : targetType.trim();
        Page<AuditLog> page = auditLogRepository.searchAuditLogs(a, t, actorId, from, to, pageable);
        return new PageResponse<>(page.getContent().stream().map(adminService::toAuditLogResponse).toList(),
            page.getTotalElements(), null, page.hasNext());
    }

    // ── Platform Settings & Safe System Info ────────────────────────────────
    @Transactional
    public PlatformSettingsResponse getSettings() {
        PlatformSettings settings = getOrCreateDefaultSettings();
        return toSettingsResponse(settings);
    }

    @Transactional
    public PlatformSettingsResponse updateSettings(UUID adminId, PlatformSettingsRequest req) {
        PlatformSettings settings = getOrCreateDefaultSettings();
        Map<String, Object> before = Map.of(
            "marketplaceName", settings.getMarketplaceName(),
            "defaultCommissionBps", settings.getDefaultCommissionBps(),
            "maintenanceMode", settings.getMaintenanceMode()
        );

        settings.setMarketplaceName(req.getMarketplaceName().trim());
        settings.setSupportEmail(req.getSupportEmail());
        settings.setSupportPhone(req.getSupportPhone());
        settings.setDefaultCommissionBps(req.getDefaultCommissionBps());
        settings.setDefaultTaxRatePercent(req.getDefaultTaxRatePercent());
        settings.setFreeShippingThresholdPaisa(req.getFreeShippingThresholdPaisa());
        settings.setStandardShippingFeePaisa(req.getStandardShippingFeePaisa());
        settings.setDefaultReturnWindowDays(req.getDefaultReturnWindowDays());
        settings.setMaintenanceMode(req.getMaintenanceMode());
        settings.setMaintenanceMessage(req.getMaintenanceMessage());
        settings.setUpdatedBy(adminId);

        settings = settingsRepository.save(settings);
        auditLogService.record(adminId, "ROLE_ADMIN", "UPDATE_PLATFORM_SETTINGS", "PLATFORM_SETTINGS", settings.getId(),
            before, Map.of("marketplaceName", settings.getMarketplaceName(),
                "defaultCommissionBps", settings.getDefaultCommissionBps(),
                "maintenanceMode", settings.getMaintenanceMode()), null);

        return toSettingsResponse(settings);
    }

    public SystemInfoResponse getSystemInfo() {
        boolean dbHealthy = false;
        try (Connection conn = dataSource.getConnection()) {
            dbHealthy = conn.isValid(2);
        } catch (Exception ignored) {}

        boolean redisHealthy = false;
        if (redisConnectionFactory.isPresent()) {
            try (var conn = redisConnectionFactory.get().getConnection()) {
                redisHealthy = "PONG".equalsIgnoreCase(conn.ping());
            } catch (Exception ignored) {}
        }

        Runtime runtime = Runtime.getRuntime();
        long uptimeSeconds = ManagementFactory.getRuntimeMXBean().getUptime() / 1000L;
        long maxMb = runtime.maxMemory() / (1024L * 1024L);
        long usedMb = (runtime.totalMemory() - runtime.freeMemory()) / (1024L * 1024L);

        return SystemInfoResponse.builder()
            .applicationName(environment.getProperty("spring.application.name", "marketplace-backend"))
            .activeProfiles(Arrays.asList(environment.getActiveProfiles()))
            .javaVersion(System.getProperty("java.version"))
            .uptimeSeconds(uptimeSeconds)
            .maxMemoryMb(maxMb)
            .usedMemoryMb(usedMb)
            .databaseHealthy(dbHealthy)
            .redisHealthy(redisHealthy)
            .serverTime(Instant.now())
            .build();
    }

    private PlatformSettings getOrCreateDefaultSettings() {
        return settingsRepository.findBySettingKey(DEFAULT_SETTING_KEY)
            .orElseGet(() -> settingsRepository.save(PlatformSettings.builder()
                .settingKey(DEFAULT_SETTING_KEY)
                .build()));
    }

    private PlatformSettingsResponse toSettingsResponse(PlatformSettings s) {
        return PlatformSettingsResponse.builder()
            .id(s.getId())
            .marketplaceName(s.getMarketplaceName())
            .supportEmail(s.getSupportEmail())
            .supportPhone(s.getSupportPhone())
            .defaultCommissionBps(s.getDefaultCommissionBps())
            .defaultTaxRatePercent(s.getDefaultTaxRatePercent())
            .freeShippingThresholdPaisa(s.getFreeShippingThresholdPaisa())
            .standardShippingFeePaisa(s.getStandardShippingFeePaisa())
            .defaultReturnWindowDays(s.getDefaultReturnWindowDays())
            .maintenanceMode(s.getMaintenanceMode())
            .maintenanceMessage(s.getMaintenanceMessage())
            .updatedBy(s.getUpdatedBy())
            .updatedAt(s.getUpdatedAt())
            .build();
    }

    // ── CSV Exports (with CSV formula-injection protection) ────────────────
    @Transactional(readOnly = true)
    public String exportResourceCsv(UUID adminId, String resource) {
        String key = resource == null ? "" : resource.trim().toLowerCase();
        StringBuilder sb = new StringBuilder();
        Pageable limit = PageRequest.of(0, 2000, Sort.by(Sort.Direction.DESC, "createdAt"));

        switch (key) {
            case "orders" -> {
                sb.append("OrderNumber,Status,TotalINR,DiscountINR,TaxINR,ShippingINR,CreatedAt\n");
                for (Order o : orderRepository.findAll(limit)) {
                    sb.append(csvRow(
                        o.getOrderNumber(),
                        o.getStatus().name(),
                        paisaToInr(o.getTotalPaisa()),
                        paisaToInr(o.getDiscountPaisa()),
                        paisaToInr(o.getTaxPaisa()),
                        paisaToInr(o.getShippingPaisa()),
                        o.getCreatedAt()
                    ));
                }
            }
            case "sellers" -> {
                sb.append("BusinessName,BusinessType,Status,OnboardingStatus,CommissionBps,GST,PAN,TotalOrders\n");
                for (Seller s : sellerRepository.findAll(limit)) {
                    sb.append(csvRow(
                        s.getBusinessName(),
                        s.getBusinessType(),
                        s.getStatus(),
                        s.getOnboardingStatus(),
                        s.getCommissionRateBps(),
                        s.getGstNumber(),
                        s.getPanNumber(),
                        s.getTotalOrders()
                    ));
                }
            }
            case "customers" -> {
                sb.append("Name,Email,Phone,UserType,Status,RegisteredAt\n");
                for (User u : userRepository.searchUsers(null, UserType.CUSTOMER, null, limit)) {
                    sb.append(csvRow(u.getName(), u.getEmail(), u.getPhone(), u.getUserType(), u.getStatus(), u.getCreatedAt()));
                }
            }
            case "products" -> {
                sb.append("Title,Slug,Status,CreatedAt\n");
                for (Product p : productRepository.findAll(limit)) {
                    sb.append(csvRow(p.getTitle(), p.getSlug(), p.getStatus(), p.getCreatedAt()));
                }
            }
            case "payments" -> {
                sb.append("RazorpayOrderId,RazorpayPaymentId,AmountINR,Method,Status,CreatedAt\n");
                for (PaymentIntent p : paymentIntentRepository.findAll(limit)) {
                    sb.append(csvRow(p.getRazorpayOrderId(), p.getRazorpayPaymentId(),
                        paisaToInr(p.getAmountPaisa()), p.getMethod(), p.getStatus(), p.getCreatedAt()));
                }
            }
            case "settlements" -> {
                sb.append("SettlementId,SellerId,PeriodStart,PeriodEnd,GrossINR,CommissionINR,TaxINR,NetPayableINR,Status,PayoutRef\n");
                for (SellerSettlement s : settlementRepository.findAll(limit)) {
                    sb.append(csvRow(s.getId(), s.getSellerId(), s.getPeriodStart(), s.getPeriodEnd(),
                        paisaToInr(s.getGrossAmountPaisa()), paisaToInr(s.getCommissionPaisa()),
                        paisaToInr(s.getTaxOnCommissionPaisa()), paisaToInr(s.getNetAmountPaisa()),
                        s.getStatus(), s.getPayoutReference()));
                }
            }
            case "audit-logs" -> {
                sb.append("CreatedAt,ActorRole,ActorId,Action,TargetType,TargetId,IpAddress,Reason\n");
                for (AuditLog a : auditLogRepository.findAll(limit)) {
                    sb.append(csvRow(a.getCreatedAt(), a.getActorRole(), a.getActorId(), a.getAction(),
                        a.getTargetType(), a.getTargetId(), a.getIpAddress(), a.getReason()));
                }
            }
            default -> throw new BusinessRuleException("Unsupported export resource: " + resource, "INVALID_EXPORT_RESOURCE");
        }

        auditLogService.record(adminId, "ROLE_ADMIN", "EXPORT_CSV", "EXPORT", null,
            null, Map.of("resource", key), "Admin exported CSV report");
        return sb.toString();
    }

    private String paisaToInr(Long paisa) {
        if (paisa == null) return "0.00";
        return String.format(Locale.US, "%.2f", paisa / 100.0);
    }

    private String csvRow(Object... values) {
        StringBuilder row = new StringBuilder();
        for (int i = 0; i < values.length; i++) {
            if (i > 0) row.append(',');
            row.append(escapeCsv(values[i] != null ? values[i].toString() : ""));
        }
        row.append('\n');
        return row.toString();
    }

    private String escapeCsv(String raw) {
        if (raw == null) return "";
        String sanitized = raw;
        if (!sanitized.isEmpty()) {
            char first = sanitized.charAt(0);
            if (first == '=' || first == '+' || first == '-' || first == '@' || first == '\t' || first == '\r') {
                sanitized = "'" + sanitized;
            }
        }
        if (sanitized.contains(",") || sanitized.contains("\"") || sanitized.contains("\n") || sanitized.contains("\r")) {
            return "\"" + sanitized.replace("\"", "\"\"") + "\"";
        }
        return sanitized;
    }
}
