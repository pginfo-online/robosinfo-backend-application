package com.ecommerce.marketplace.wms.service;

import com.ecommerce.marketplace.common.exception.BusinessRuleException;
import com.ecommerce.marketplace.common.exception.ResourceNotFoundException;
import com.ecommerce.marketplace.identity.model.User;
import com.ecommerce.marketplace.identity.repository.RefreshTokenRepository;
import com.ecommerce.marketplace.identity.repository.UserRepository;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;

/** Dashboard counts and the staff member's own account (profile, password). */
@Service
@RequiredArgsConstructor
public class WmsDashboardOps {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    private final NamedParameterJdbcTemplate sql;
    private final UserRepository userRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final PasswordEncoder passwordEncoder;

    public record Dashboard(long inboundPending, long picksPending, long readyToPack, long packed, long dispatchedToday,
                            long returnsInbound, long returnsAwaitingQc, long lowStock, long outOfStock, long awaitingPutaway) {}
    public record Profile(UUID id, String name, String email, String phone) {}
    public record ProfileRequest(@NotBlank(message = "Name is required") @Size(min = 2, max = 100, message = "Name must be 2-100 characters") String name) {}
    public record PasswordRequest(@NotBlank(message = "Current password is required") String currentPassword,
                                  @NotBlank @Size(min = 8, max = 100, message = "New password must be 8-100 characters")
                                  @Pattern(regexp = "^(?=.*[A-Za-z])(?=.*\\d).+$", message = "New password must contain a letter and a number") String newPassword) {}

    @Transactional(readOnly = true)
    public Dashboard dashboard(UUID w) {
        LocalDate today = LocalDate.now(IST);
        MapSqlParameterSource p = new MapSqlParameterSource("w", w)
            .addValue("from", Timestamp.from(today.atStartOfDay(IST).toInstant()))
            .addValue("to", Timestamp.from(today.plusDays(1).atStartOfDay(IST).toInstant()));
        long inbound = count("SELECT COUNT(*) FROM warehouse_schema.goods_receipt_notes WHERE warehouse_id = :w AND status IN ('EXPECTED','RECEIVED')", p);
        String stage = """
            SELECT COUNT(*) FROM shipping_schema.shipments s
            LEFT JOIN warehouse_schema.packing_slips ps ON ps.shipment_id = s.id
            LEFT JOIN (SELECT pi.shipment_id, SUM(CASE WHEN pi.is_verified THEN 0 ELSE 1 END) AS unverified
                       FROM warehouse_schema.picklist_items pi JOIN warehouse_schema.picklists pl ON pl.id = pi.picklist_id
                       WHERE pl.status <> 'CANCELLED' GROUP BY pi.shipment_id) pk ON pk.shipment_id = s.id
            WHERE s.warehouse_id = :w AND s.status = 'CREATED' AND ps.id IS NULL
            """;
        long picks = count(stage + " AND (pk.shipment_id IS NULL OR pk.unverified > 0)", p);
        long readyToPack = count(stage + " AND pk.shipment_id IS NOT NULL AND pk.unverified = 0", p);
        long packed = count("""
            SELECT COUNT(*) FROM shipping_schema.shipments s JOIN warehouse_schema.packing_slips ps ON ps.shipment_id = s.id
            WHERE s.warehouse_id = :w AND s.status = 'CREATED'
            """, p);
        long dispatched = count("""
            SELECT COUNT(DISTINCT s.id) FROM shipping_schema.shipments s
            JOIN shipping_schema.shipment_items si ON si.shipment_id = s.id
            JOIN order_schema.order_items oi ON oi.id = si.order_item_id
            WHERE s.warehouse_id = :w AND oi.shipped_at >= :from AND oi.shipped_at < :to
            """, p);
        String returns = "SELECT COUNT(*) FROM order_schema.return_requests r JOIN order_schema.order_items oi ON oi.id = r.order_item_id WHERE oi.fulfillment_warehouse_id = :w";
        long returnsInbound = count(returns + " AND r.status IN ('APPROVED','PICKUP_SCHEDULED','PICKED_UP','IN_TRANSIT')", p);
        long awaitingQc = count(returns + " AND r.status = 'RECEIVED_AT_WAREHOUSE'", p);
        String inv = "SELECT COUNT(*) FROM inventory_schema.inventory WHERE warehouse_id = :w";
        long low = count(inv + " AND (physical_qty - reserved_qty - damaged_qty) > 0 AND (physical_qty - reserved_qty - damaged_qty) <= COALESCE(safety_buffer, 10)", p);
        long out = count(inv + " AND (physical_qty - reserved_qty - damaged_qty) <= 0", p);
        long putaway = count("""
            SELECT COUNT(*) FROM inventory_schema.inventory inv
            LEFT JOIN (SELECT inventory_id, SUM(qty) AS q FROM warehouse_schema.bin_stock GROUP BY inventory_id) b ON b.inventory_id = inv.id
            LEFT JOIN (""" + WmsStock.COMMITTED_UNPICKED + """
            ) c ON c.variant_id = inv.variant_id AND c.seller_id = inv.seller_id
            WHERE inv.warehouse_id = :w AND inv.physical_qty + COALESCE(c.q, 0) - COALESCE(b.q, 0) > 0
            """, p);
        return new Dashboard(inbound, picks, readyToPack, packed, dispatched, returnsInbound, awaitingQc, low, out, putaway);
    }

    @Transactional(readOnly = true)
    public Profile profile(UUID userId) {
        User u = userRepository.findById(userId).orElseThrow(() -> new ResourceNotFoundException("User", userId.toString()));
        return new Profile(u.getId(), u.getName(), u.getEmail(), u.getPhone());
    }

    @Transactional
    public Profile updateProfile(UUID userId, ProfileRequest req) {
        User u = userRepository.findById(userId).orElseThrow(() -> new ResourceNotFoundException("User", userId.toString()));
        u.setName(req.name().trim());
        userRepository.save(u);
        return new Profile(u.getId(), u.getName(), u.getEmail(), u.getPhone());
    }

    @Transactional
    public void changePassword(UUID userId, PasswordRequest req) {
        User u = userRepository.findById(userId).orElseThrow(() -> new ResourceNotFoundException("User", userId.toString()));
        if (u.getPasswordHash() == null || !passwordEncoder.matches(req.currentPassword(), u.getPasswordHash())) {
            throw new BusinessRuleException("Current password is incorrect", "INVALID_CURRENT_PASSWORD");
        }
        if (passwordEncoder.matches(req.newPassword(), u.getPasswordHash())) {
            throw new BusinessRuleException("New password must be different from the current one", "PASSWORD_UNCHANGED");
        }
        u.setPasswordHash(passwordEncoder.encode(req.newPassword()));
        userRepository.save(u);
        refreshTokenRepository.revokeAllByUserId(userId);
    }

    private long count(String q, MapSqlParameterSource p) {
        Long n = sql.queryForObject(q, p, Long.class);
        return n == null ? 0 : n;
    }
}
