package com.ecommerce.marketplace.admin.service;

import com.ecommerce.marketplace.admin.dto.*;
import com.ecommerce.marketplace.audit.service.AuditLogService;
import com.ecommerce.marketplace.cart.model.Cart;
import com.ecommerce.marketplace.cart.repository.CartRepository;
import com.ecommerce.marketplace.catalog.model.Product;
import com.ecommerce.marketplace.catalog.model.ProductImage;
import com.ecommerce.marketplace.catalog.model.ProductVariant;
import com.ecommerce.marketplace.catalog.repository.ProductImageRepository;
import com.ecommerce.marketplace.catalog.repository.ProductVariantRepository;
import com.ecommerce.marketplace.common.dto.PageResponse;
import com.ecommerce.marketplace.common.exception.BusinessRuleException;
import com.ecommerce.marketplace.common.exception.ResourceNotFoundException;
import com.ecommerce.marketplace.delivery.dto.ShipmentResponse;
import com.ecommerce.marketplace.delivery.model.Shipment;
import com.ecommerce.marketplace.delivery.model.ShipmentStatus;
import com.ecommerce.marketplace.delivery.repository.ShipmentRepository;
import com.ecommerce.marketplace.delivery.service.ShipmentService;
import com.ecommerce.marketplace.finance.dto.SettlementResponse;
import com.ecommerce.marketplace.finance.model.LedgerAccount;
import com.ecommerce.marketplace.finance.model.SellerSettlement;
import com.ecommerce.marketplace.finance.model.SettlementStatus;
import com.ecommerce.marketplace.finance.repository.LedgerAccountRepository;
import com.ecommerce.marketplace.finance.repository.LedgerEntryRepository;
import com.ecommerce.marketplace.finance.repository.SellerSettlementRepository;
import com.ecommerce.marketplace.finance.service.FinanceService;
import com.ecommerce.marketplace.identity.model.RoleName;
import com.ecommerce.marketplace.identity.model.User;
import com.ecommerce.marketplace.identity.repository.UserRepository;
import com.ecommerce.marketplace.inventory.dto.AdjustStockRequest;
import com.ecommerce.marketplace.inventory.dto.InventoryDetailResponse;
import com.ecommerce.marketplace.inventory.dto.InventoryStockResponse;
import com.ecommerce.marketplace.inventory.dto.StockAuditLogResponse;
import com.ecommerce.marketplace.inventory.model.Inventory;
import com.ecommerce.marketplace.inventory.model.InventoryLedger;
import com.ecommerce.marketplace.inventory.repository.InventoryLedgerRepository;
import com.ecommerce.marketplace.inventory.repository.InventoryRepository;
import com.ecommerce.marketplace.inventory.service.InventoryService;
import com.ecommerce.marketplace.notification.dto.NotificationResponse;
import com.ecommerce.marketplace.notification.model.NotificationChannel;
import com.ecommerce.marketplace.notification.model.NotificationLog;
import com.ecommerce.marketplace.notification.model.NotificationStatus;
import com.ecommerce.marketplace.notification.repository.NotificationLogRepository;
import com.ecommerce.marketplace.order.model.OrderStatus;
import com.ecommerce.marketplace.order.repository.OrderRepository;
import com.ecommerce.marketplace.payment.dto.RefundRequest;
import com.ecommerce.marketplace.payment.dto.RefundResponse;
import com.ecommerce.marketplace.payment.model.*;
import com.ecommerce.marketplace.payment.repository.PaymentIntentRepository;
import com.ecommerce.marketplace.payment.repository.RefundRepository;
import com.ecommerce.marketplace.payment.repository.WebhookEventRepository;
import com.ecommerce.marketplace.payment.service.PaymentService;
import com.ecommerce.marketplace.returns.dto.ReturnResponse;
import com.ecommerce.marketplace.returns.model.ReturnRequest;
import com.ecommerce.marketplace.returns.model.ReturnStatus;
import com.ecommerce.marketplace.returns.repository.ReturnRequestRepository;
import com.ecommerce.marketplace.returns.service.ReturnService;
import com.ecommerce.marketplace.review.dto.ReviewResponse;
import com.ecommerce.marketplace.review.model.Review;
import com.ecommerce.marketplace.review.model.ReviewStatus;
import com.ecommerce.marketplace.review.repository.ReviewRepository;
import com.ecommerce.marketplace.review.service.ReviewService;
import com.ecommerce.marketplace.seller.repository.SellerRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class AdminOperationsService {

    private final PaymentIntentRepository paymentIntentRepository;
    private final RefundRepository refundRepository;
    private final WebhookEventRepository webhookEventRepository;
    private final PaymentService paymentService;
    private final ReturnRequestRepository returnRequestRepository;
    private final ReturnService returnService;
    private final InventoryRepository inventoryRepository;
    private final InventoryLedgerRepository inventoryLedgerRepository;
    private final InventoryService inventoryService;
    private final ProductVariantRepository variantRepository;
    private final ProductImageRepository imageRepository;
    private final ShipmentRepository shipmentRepository;
    private final ShipmentService shipmentService;
    private final OrderRepository orderRepository;
    private final LedgerAccountRepository ledgerAccountRepository;
    private final LedgerEntryRepository ledgerEntryRepository;
    private final SellerSettlementRepository settlementRepository;
    private final FinanceService financeService;
    private final SellerRepository sellerRepository;
    private final ReviewRepository reviewRepository;
    private final ReviewService reviewService;
    private final NotificationLogRepository notificationLogRepository;
    private final UserRepository userRepository;
    private final CartRepository cartRepository;
    private final AdminService adminService;
    private final AuditLogService auditLogService;

    // ── Payments, Refunds & Webhooks ────────────────────────────────────────
    @Transactional(readOnly = true)
    public PageResponse<AdminPaymentResponse> getPayments(PaymentStatus status, UUID orderId, String search, Pageable pageable) {
        String q = (search == null || search.isBlank()) ? null : search.trim();
        Page<PaymentIntent> page = paymentIntentRepository.searchPayments(status, orderId, q, pageable);
        return new PageResponse<>(page.getContent().stream().map(adminService::toAdminPaymentResponse).toList(),
            page.getTotalElements(), null, page.hasNext());
    }

    @Transactional(readOnly = true)
    public AdminPaymentResponse getPaymentById(UUID paymentId) {
        PaymentIntent p = paymentIntentRepository.findById(paymentId)
            .orElseThrow(() -> new ResourceNotFoundException("Payment Intent", paymentId.toString()));
        return adminService.toAdminPaymentResponse(p);
    }

    @Transactional(readOnly = true)
    public PageResponse<AdminRefundResponse> getRefunds(RefundStatus status, Pageable pageable) {
        Page<Refund> page = status != null ? refundRepository.findByStatus(status, pageable) : refundRepository.findAll(pageable);
        return new PageResponse<>(page.getContent().stream().map(adminService::toAdminRefundResponse).toList(),
            page.getTotalElements(), null, page.hasNext());
    }

    @Transactional
    public RefundResponse initiateRefund(UUID adminId, RefundRequest request) {
        RefundResponse resp = paymentService.createRefund(adminId, request);
        auditLogService.record(adminId, "ROLE_ADMIN", "INITIATE_REFUND", "REFUND", resp.getId(),
            null, Map.of("orderId", request.getOrderId().toString(), "amountPaisa", request.getAmountPaisa()),
            request.getReason());
        return resp;
    }

    @Transactional(readOnly = true)
    public PageResponse<AdminWebhookResponse> getWebhookEvents(Pageable pageable) {
        Page<WebhookEvent> page = webhookEventRepository.findAll(pageable);
        List<AdminWebhookResponse> data = page.getContent().stream()
            .map(w -> AdminWebhookResponse.builder()
                .id(w.getId())
                .provider(w.getProvider())
                .eventId(w.getEventId())
                .eventType(w.getEventType())
                .status(w.getStatus())
                .errorMessage(w.getErrorMessage())
                .processedAt(w.getProcessedAt())
                .receivedAt(w.getReceivedAt())
                .build())
            .toList();
        return new PageResponse<>(data, page.getTotalElements(), null, page.hasNext());
    }

    // ── Returns ─────────────────────────────────────────────────────────────
    @Transactional(readOnly = true)
    public PageResponse<ReturnResponse> getReturns(ReturnStatus status, Pageable pageable) {
        Page<ReturnRequest> page = status != null
            ? returnRequestRepository.findByStatus(status, pageable)
            : returnRequestRepository.findAll(pageable);
        return new PageResponse<>(page.getContent().stream().map(returnService::toResponse).toList(),
            page.getTotalElements(), null, page.hasNext());
    }

    // ── Cross-Seller Inventory Oversight ────────────────────────────────────
    @Transactional(readOnly = true)
    public PageResponse<InventoryDetailResponse> getAllInventory(String statusFilter, String search, Pageable pageable) {
        Page<Inventory> page = inventoryRepository.findAll(pageable);
        List<InventoryDetailResponse> list = page.getContent().stream()
            .map(this::toInventoryDetail)
            .filter(item -> {
                if (statusFilter != null && !statusFilter.isBlank() && !"ALL".equalsIgnoreCase(statusFilter)) {
                    if (!statusFilter.equalsIgnoreCase(item.getStockStatus())) {
                        return false;
                    }
                }
                if (search != null && !search.isBlank()) {
                    String q = search.toLowerCase().trim();
                    return (item.getProductTitle() != null && item.getProductTitle().toLowerCase().contains(q))
                        || (item.getSku() != null && item.getSku().toLowerCase().contains(q));
                }
                return true;
            })
            .toList();
        return new PageResponse<>(list, page.getTotalElements(), null, page.hasNext());
    }

    @Transactional(readOnly = true)
    public PageResponse<StockAuditLogResponse> getAllInventoryLogs(Pageable pageable) {
        Page<InventoryLedger> page = inventoryLedgerRepository.findAll(pageable);
        List<StockAuditLogResponse> logs = page.getContent().stream().map(ledger -> {
            Inventory inv = inventoryRepository.findById(ledger.getInventoryId()).orElse(null);
            UUID variantId = inv != null ? inv.getVariantId() : null;
            ProductVariant variant = variantId != null ? variantRepository.findById(variantId).orElse(null) : null;
            Product product = variant != null ? variant.getProduct() : null;
            return StockAuditLogResponse.builder()
                .id(ledger.getId())
                .inventoryId(ledger.getInventoryId())
                .variantId(variantId)
                .sku(variant != null ? variant.getSku() : "N/A")
                .productTitle(product != null ? product.getTitle() : "Unknown Product")
                .eventType(ledger.getEventType())
                .qtyChange(ledger.getQtyChange())
                .referenceType(ledger.getReferenceType())
                .referenceId(ledger.getReferenceId())
                .reason(ledger.getReason())
                .actorId(ledger.getActorId())
                .createdAt(ledger.getCreatedAt())
                .build();
        }).toList();
        return new PageResponse<>(logs, page.getTotalElements(), null, page.hasNext());
    }

    @Transactional
    public InventoryStockResponse adjustSellerStock(UUID adminId, UUID sellerId, AdjustStockRequest request) {
        InventoryStockResponse resp = inventoryService.adjustStock(sellerId, request);
        auditLogService.record(adminId, "ROLE_ADMIN", "ADJUST_INVENTORY", "INVENTORY", resp.getId(),
            null, Map.of("sellerId", sellerId.toString(), "variantId", request.getVariantId().toString(),
                "qtyChange", request.getQtyChange()), request.getReason());
        return resp;
    }

    @Transactional
    public void updateInventorySafetyStock(UUID adminId, UUID inventoryId, int safetyStock) {
        Inventory inv = inventoryRepository.findById(inventoryId)
            .orElseThrow(() -> new ResourceNotFoundException("Inventory", inventoryId.toString()));
        int before = inv.getSafetyBuffer() != null ? inv.getSafetyBuffer() : 10;
        inv.setSafetyBuffer(Math.max(0, safetyStock));
        inventoryRepository.save(inv);
        auditLogService.record(adminId, "ROLE_ADMIN", "UPDATE_SAFETY_STOCK", "INVENTORY", inventoryId,
            Map.of("safetyBuffer", before), Map.of("safetyBuffer", inv.getSafetyBuffer()), null);
    }

    // ── Shipments & Delivery Partners ───────────────────────────────────────
    @Transactional(readOnly = true)
    public PageResponse<ShipmentResponse> getShipments(ShipmentStatus status, Pageable pageable) {
        Page<Shipment> page = status != null
            ? shipmentRepository.findByStatus(status, pageable)
            : shipmentRepository.findAll(pageable);
        return new PageResponse<>(page.getContent().stream().map(shipmentService::toResponse).toList(),
            page.getTotalElements(), null, page.hasNext());
    }

    @Transactional(readOnly = true)
    public List<AdminUserSummaryResponse> getDeliveryPartners() {
        return userRepository.findAllByRolesIn(List.of(RoleName.ROLE_DELIVERY_PARTNER.name())).stream()
            .map(u -> AdminUserSummaryResponse.builder()
                .id(u.getId())
                .name(u.getName() != null ? u.getName() : u.getPhone())
                .email(u.getEmail())
                .phone(u.getPhone())
                .userType(u.getUserType())
                .status(u.getStatus())
                .roles(u.getRoles().stream().map(r -> r.getRole()).toList())
                .createdAt(u.getCreatedAt())
                .build())
            .toList();
    }

    // ── Finance & Settlements ───────────────────────────────────────────────
    @Transactional(readOnly = true)
    public AdminFinanceOverviewResponse getAdminFinanceOverview() {
        long gmv = orderRepository.sumTotalPaisaByStatusIn(List.of(
            OrderStatus.PAID, OrderStatus.PROCESSING, OrderStatus.SHIPPED, OrderStatus.DELIVERED));
        long captured = paymentIntentRepository.sumAmountPaisaByStatus(PaymentStatus.CAPTURED);
        long refunds = refundRepository.sumAmountPaisaByStatus(RefundStatus.PROCESSED);
        long pendingSettlements = settlementRepository.sumNetAmountPaisaByStatus(SettlementStatus.PENDING)
            + settlementRepository.sumNetAmountPaisaByStatus(SettlementStatus.CALCULATED);
        long approvedSettlements = settlementRepository.sumNetAmountPaisaByStatus(SettlementStatus.APPROVED);
        long paidSettlements = settlementRepository.sumNetAmountPaisaByStatus(SettlementStatus.PAID);

        return AdminFinanceOverviewResponse.builder()
            .gmvPaisa(gmv)
            .capturedPaymentsPaisa(captured)
            .totalRefundsPaisa(refunds)
            .pendingSettlementsPaisa(pendingSettlements)
            .approvedSettlementsPaisa(approvedSettlements)
            .paidSettlementsPaisa(paidSettlements)
            .totalLedgerAccounts(ledgerAccountRepository.count())
            .totalLedgerEntries(ledgerEntryRepository.count())
            .build();
    }

    @Transactional(readOnly = true)
    public List<AdminLedgerAccountResponse> getLedgerAccounts() {
        return ledgerAccountRepository.findAll().stream()
            .map(a -> AdminLedgerAccountResponse.builder()
                .id(a.getId())
                .name(a.getName())
                .accountType(a.getAccountType())
                .ownerType(a.getOwnerType())
                .ownerId(a.getOwnerId())
                .balancePaisa(a.getBalancePaisa())
                .currency(a.getCurrency())
                .isSystem(a.getIsSystem())
                .createdAt(a.getCreatedAt())
                .build())
            .toList();
    }

    @Transactional(readOnly = true)
    public PageResponse<SettlementResponse> getSettlements(SettlementStatus status, UUID sellerId, Pageable pageable) {
        Page<SellerSettlement> page = settlementRepository.searchSettlements(status, sellerId, pageable);
        List<SettlementResponse> list = page.getContent().stream().map(s -> SettlementResponse.builder()
            .id(s.getId())
            .sellerId(s.getSellerId())
            .periodStart(s.getPeriodStart())
            .periodEnd(s.getPeriodEnd())
            .grossSalesPaisa(s.getGrossAmountPaisa())
            .commissionPaisa(s.getCommissionPaisa())
            .taxDeductedPaisa(s.getTaxOnCommissionPaisa())
            .netPayablePaisa(s.getNetAmountPaisa())
            .status(s.getStatus())
            .payoutReference(s.getPayoutReference())
            .paidAt(s.getPaidAt())
            .build()).toList();
        return new PageResponse<>(list, page.getTotalElements(), null, page.hasNext());
    }

    @Transactional
    public SettlementResponse generateSettlement(UUID adminId, AdminSettlementGenerateRequest req) {
        if (!sellerRepository.existsById(req.getSellerId())) {
            throw new ResourceNotFoundException("Seller", req.getSellerId().toString());
        }
        if (req.getPeriodEnd().isBefore(req.getPeriodStart())) {
            throw new BusinessRuleException("Period end date must be on or after start date", "INVALID_DATE_RANGE");
        }
        SettlementResponse resp = financeService.generateSettlement(
            req.getSellerId(), req.getPeriodStart(), req.getPeriodEnd(),
            req.getGrossPaisa(), req.getCommissionPaisa(), req.getTaxPaisa());
        auditLogService.record(adminId, "ROLE_ADMIN", "GENERATE_SETTLEMENT", "SETTLEMENT", resp.getId(),
            null, Map.of("sellerId", req.getSellerId().toString(), "netPayablePaisa", resp.getNetPayablePaisa()), null);
        return resp;
    }

    @Transactional
    public SettlementResponse approveSettlement(UUID adminId, UUID settlementId) {
        SellerSettlement s = settlementRepository.findById(settlementId)
            .orElseThrow(() -> new ResourceNotFoundException("Settlement", settlementId.toString()));
        if (s.getStatus() == SettlementStatus.PAID) {
            throw new BusinessRuleException("Settlement is already paid", "INVALID_SETTLEMENT_STATUS");
        }
        s.setStatus(SettlementStatus.APPROVED);
        s.setApprovedBy(adminId);
        s = settlementRepository.save(s);
        auditLogService.record(adminId, "ROLE_ADMIN", "APPROVE_SETTLEMENT", "SETTLEMENT", settlementId,
            null, Map.of("status", SettlementStatus.APPROVED.name()), null);
        return toSettlementResponse(s);
    }

    @Transactional
    public SettlementResponse paySettlement(UUID adminId, UUID settlementId, String payoutReference) {
        SellerSettlement s = settlementRepository.findById(settlementId)
            .orElseThrow(() -> new ResourceNotFoundException("Settlement", settlementId.toString()));
        if (s.getStatus() != SettlementStatus.APPROVED && s.getStatus() != SettlementStatus.CALCULATED) {
            throw new BusinessRuleException("Settlement must be APPROVED or CALCULATED before payout", "INVALID_SETTLEMENT_STATUS");
        }
        s.setStatus(SettlementStatus.PAID);
        s.setPayoutReference(payoutReference.trim());
        s.setPaidAt(Instant.now());
        s = settlementRepository.save(s);
        auditLogService.record(adminId, "ROLE_ADMIN", "PAY_SETTLEMENT", "SETTLEMENT", settlementId,
            null, Map.of("status", SettlementStatus.PAID.name(), "payoutReference", payoutReference), null);
        return toSettlementResponse(s);
    }

    // ── Reviews Moderation ──────────────────────────────────────────────────
    @Transactional(readOnly = true)
    public PageResponse<ReviewResponse> getReviews(ReviewStatus status, Integer rating, String search, Pageable pageable) {
        String q = (search == null || search.isBlank()) ? null : search.trim();
        Page<Review> page = reviewRepository.searchAdminReviews(status, rating, q, pageable);
        return new PageResponse<>(page.getContent().stream().map(reviewService::toResponse).toList(),
            page.getTotalElements(), null, page.hasNext());
    }

    @Transactional
    public ReviewResponse moderateReview(UUID adminId, UUID reviewId, ReviewStatus status, String reason) {
        Review review = reviewRepository.findById(reviewId)
            .orElseThrow(() -> new ResourceNotFoundException("Review", reviewId.toString()));
        String before = review.getStatus().name();
        review.setStatus(status);
        review = reviewRepository.save(review);
        auditLogService.record(adminId, "ROLE_ADMIN", "MODERATE_REVIEW", "REVIEW", reviewId,
            Map.of("status", before), Map.of("status", status.name()), reason);
        return reviewService.toResponse(review);
    }

    // ── Notifications Oversight & Dispatch ──────────────────────────────────
    @Transactional(readOnly = true)
    public PageResponse<NotificationResponse> getNotificationLogs(NotificationChannel channel, String search, Pageable pageable) {
        String q = (search == null || search.isBlank()) ? null : search.trim();
        Page<NotificationLog> page = notificationLogRepository.searchLogs(channel, q, pageable);
        List<NotificationResponse> list = page.getContent().stream()
            .map(n -> NotificationResponse.builder()
                .id(n.getId())
                .userId(n.getUserId())
                .type(n.getType())
                .channel(n.getChannel())
                .title(n.getTitle())
                .body(n.getBody())
                .status(n.getStatus())
                .sentAt(n.getSentAt())
                .build())
            .toList();
        return new PageResponse<>(list, page.getTotalElements(), null, page.hasNext());
    }

    @Transactional
    public NotificationResponse sendAdminNotification(UUID adminId, AdminSendNotificationRequest req) {
        if (!userRepository.existsById(req.getUserId())) {
            throw new ResourceNotFoundException("User", req.getUserId().toString());
        }
        NotificationLog logEntry = NotificationLog.builder()
            .userId(req.getUserId())
            .type(req.getType())
            .channel(req.getChannel())
            .title(req.getTitle().trim())
            .body(req.getBody().trim())
            .status(NotificationStatus.SENT)
            .sentAt(Instant.now())
            .build();
        logEntry = notificationLogRepository.save(logEntry);
        auditLogService.record(adminId, "ROLE_ADMIN", "SEND_NOTIFICATION", "USER", req.getUserId(),
            null, Map.of("channel", req.getChannel().name(), "title", req.getTitle()), null);
        return NotificationResponse.builder()
            .id(logEntry.getId())
            .userId(logEntry.getUserId())
            .type(logEntry.getType())
            .channel(logEntry.getChannel())
            .title(logEntry.getTitle())
            .body(logEntry.getBody())
            .status(logEntry.getStatus())
            .sentAt(logEntry.getSentAt())
            .build();
    }

    // ── Carts Read-Only Oversight ───────────────────────────────────────────
    @Transactional(readOnly = true)
    public PageResponse<AdminCartSummaryResponse> getCarts(Pageable pageable) {
        Page<Cart> page = cartRepository.findAll(pageable);
        Set<UUID> custIds = page.getContent().stream().map(Cart::getCustomerId).collect(Collectors.toSet());
        Map<UUID, User> users = custIds.isEmpty() ? Map.of() :
            userRepository.findAllById(custIds).stream().collect(Collectors.toMap(User::getId, Function.identity()));
        List<AdminCartSummaryResponse> data = page.getContent().stream()
            .map(c -> {
                User u = users.get(c.getCustomerId());
                return AdminCartSummaryResponse.builder()
                    .id(c.getId())
                    .customerId(c.getCustomerId())
                    .customerName(u != null && u.getName() != null ? u.getName() : "Customer")
                    .status(c.getStatus())
                    .itemCount(c.getItems() != null ? c.getItems().size() : 0)
                    .updatedAt(c.getUpdatedAt())
                    .build();
            })
            .toList();
        return new PageResponse<>(data, page.getTotalElements(), null, page.hasNext());
    }

    private SettlementResponse toSettlementResponse(SellerSettlement s) {
        return SettlementResponse.builder()
            .id(s.getId())
            .sellerId(s.getSellerId())
            .periodStart(s.getPeriodStart())
            .periodEnd(s.getPeriodEnd())
            .grossSalesPaisa(s.getGrossAmountPaisa())
            .commissionPaisa(s.getCommissionPaisa())
            .taxDeductedPaisa(s.getTaxOnCommissionPaisa())
            .netPayablePaisa(s.getNetAmountPaisa())
            .status(s.getStatus())
            .payoutReference(s.getPayoutReference())
            .paidAt(s.getPaidAt())
            .build();
    }

    private InventoryDetailResponse toInventoryDetail(Inventory inv) {
        ProductVariant variant = variantRepository.findById(inv.getVariantId()).orElse(null);
        Product product = variant != null ? variant.getProduct() : null;
        String sku = variant != null ? variant.getSku() : "";
        String productTitle = product != null ? product.getTitle() : "Unknown Product";
        String primaryImageUrl = null;
        if (product != null) {
            List<ProductImage> images = imageRepository.findByProductIdOrderByDisplayOrderAsc(product.getId());
            primaryImageUrl = images.stream()
                .filter(img -> Boolean.TRUE.equals(img.getIsPrimary()))
                .map(ProductImage::getUrl)
                .findFirst()
                .orElseGet(() -> images.stream().map(ProductImage::getUrl).findFirst().orElse(null));
        }

        int avail = inv.getAvailableQty();
        int safety = inv.getSafetyBuffer() != null ? inv.getSafetyBuffer() : 10;
        String status = avail <= 0 ? "OUT_OF_STOCK" : (avail <= safety ? "LOW_STOCK" : "IN_STOCK");

        return InventoryDetailResponse.builder()
            .id(inv.getId())
            .variantId(inv.getVariantId())
            .sellerId(inv.getSellerId())
            .warehouseId(inv.getWarehouseId())
            .sku(sku)
            .productTitle(productTitle)
            .primaryImageUrl(primaryImageUrl)
            .physicalQty(inv.getPhysicalQty())
            .reservedQty(inv.getReservedQty())
            .damagedQty(inv.getDamagedQty())
            .availableQty(avail)
            .safetyBuffer(safety)
            .stockStatus(status)
            .updatedAt(inv.getUpdatedAt())
            .build();
    }
}
