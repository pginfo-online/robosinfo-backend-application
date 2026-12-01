package com.ecommerce.marketplace.admin.service;

import com.ecommerce.marketplace.admin.dto.*;
import com.ecommerce.marketplace.audit.model.AuditLog;
import com.ecommerce.marketplace.audit.repository.AuditLogRepository;
import com.ecommerce.marketplace.audit.service.AuditLogService;
import com.ecommerce.marketplace.catalog.dto.ProductResponse;
import com.ecommerce.marketplace.catalog.model.Product;
import com.ecommerce.marketplace.catalog.model.ProductStatus;
import com.ecommerce.marketplace.catalog.repository.ProductRepository;
import com.ecommerce.marketplace.catalog.repository.SellerListingRepository;
import com.ecommerce.marketplace.catalog.service.ProductService;
import com.ecommerce.marketplace.common.dto.PageResponse;
import com.ecommerce.marketplace.common.exception.BusinessRuleException;
import com.ecommerce.marketplace.common.exception.ResourceNotFoundException;
import com.ecommerce.marketplace.delivery.dto.ShipmentResponse;
import com.ecommerce.marketplace.delivery.repository.ShipmentRepository;
import com.ecommerce.marketplace.delivery.service.ShipmentService;
import com.ecommerce.marketplace.finance.repository.LedgerEntryRepository;
import com.ecommerce.marketplace.identity.model.RoleName;
import com.ecommerce.marketplace.identity.model.User;
import com.ecommerce.marketplace.identity.model.UserAddress;
import com.ecommerce.marketplace.identity.model.UserRole;
import com.ecommerce.marketplace.identity.model.UserStatus;
import com.ecommerce.marketplace.identity.model.UserType;
import com.ecommerce.marketplace.identity.repository.UserAddressRepository;
import com.ecommerce.marketplace.identity.repository.UserRepository;
import com.ecommerce.marketplace.inventory.repository.InventoryRepository;
import com.ecommerce.marketplace.order.dto.OrderResponse;
import com.ecommerce.marketplace.order.model.Order;
import com.ecommerce.marketplace.order.model.OrderItem;
import com.ecommerce.marketplace.order.model.OrderStatus;
import com.ecommerce.marketplace.order.repository.OrderRepository;
import com.ecommerce.marketplace.order.service.OrderService;
import com.ecommerce.marketplace.payment.model.PaymentIntent;
import com.ecommerce.marketplace.payment.model.PaymentStatus;
import com.ecommerce.marketplace.payment.model.Refund;
import com.ecommerce.marketplace.payment.model.RefundStatus;
import com.ecommerce.marketplace.payment.repository.PaymentIntentRepository;
import com.ecommerce.marketplace.payment.repository.RefundRepository;
import com.ecommerce.marketplace.returns.repository.ReturnRequestRepository;
import com.ecommerce.marketplace.seller.dto.SellerProfileResponse;
import com.ecommerce.marketplace.seller.model.DocumentStatus;
import com.ecommerce.marketplace.seller.model.OnboardingStatus;
import com.ecommerce.marketplace.seller.model.Seller;
import com.ecommerce.marketplace.seller.model.SellerDocument;
import com.ecommerce.marketplace.seller.model.SellerStatus;
import com.ecommerce.marketplace.seller.repository.SellerDocumentRepository;
import com.ecommerce.marketplace.seller.repository.SellerRepository;
import com.ecommerce.marketplace.seller.service.SellerService;
import com.ecommerce.marketplace.support.model.TicketStatus;
import com.ecommerce.marketplace.support.repository.SupportTicketRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class AdminService {

    private static final List<OrderStatus> GMV_STATUSES = List.of(
        OrderStatus.PAID, OrderStatus.PROCESSING, OrderStatus.SHIPPED, OrderStatus.DELIVERED
    );

    private final SellerRepository sellerRepository;
    private final SellerDocumentRepository documentRepository;
    private final UserRepository userRepository;
    private final UserAddressRepository addressRepository;
    private final ProductRepository productRepository;
    private final SellerListingRepository listingRepository;
    private final ProductService productService;
    private final SellerService sellerService;
    private final OrderRepository orderRepository;
    private final OrderService orderService;
    private final SupportTicketRepository ticketRepository;
    private final ReturnRequestRepository returnRequestRepository;
    private final LedgerEntryRepository ledgerEntryRepository;
    private final PaymentIntentRepository paymentIntentRepository;
    private final RefundRepository refundRepository;
    private final InventoryRepository inventoryRepository;
    private final ShipmentRepository shipmentRepository;
    private final ShipmentService shipmentService;
    private final AuditLogRepository auditLogRepository;
    private final AuditLogService auditLogService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ecommerce.marketplace.notification.service.NotificationHub notificationHub;

    private void notifyUser(UUID userId, com.ecommerce.marketplace.notification.model.NotificationType type, String title, String body) {
        if (notificationHub != null && userId != null) {
            try { notificationHub.notifyInApp(userId, type, title, body); }
            catch (RuntimeException e) { log.warn("In-app notification failed for {}: {}", userId, e.getMessage()); }
        }
    }
    private final ObjectMapper objectMapper;

    @Transactional
    public SellerProfileResponse approveSeller(UUID adminId, UUID sellerId) {
        Seller seller = sellerRepository.findById(sellerId)
            .orElseThrow(() -> new ResourceNotFoundException("Seller", sellerId.toString()));

        String beforeStatus = seller.getStatus().name();
        seller.setStatus(SellerStatus.VERIFIED);
        seller.setOnboardingStatus(OnboardingStatus.APPROVED);
        seller.setRejectionReason(null);
        seller.setReviewedAt(java.time.Instant.now());
        seller = sellerRepository.save(seller);
        notifyUser(seller.getUserId(), com.ecommerce.marketplace.notification.model.NotificationType.SELLER_ACCOUNT,
            "Seller account approved", "You can now list products and fulfil orders.");

        userRepository.findById(seller.getUserId()).ifPresent(user -> {
            boolean hasRole = user.getRoles().stream()
                .anyMatch(r -> RoleName.ROLE_SELLER.name().equals(r.getRole()));
            if (!hasRole) {
                UserRole role = UserRole.builder()
                    .user(user)
                    .role(RoleName.ROLE_SELLER.name())
                    .grantedBy(adminId)
                    .build();
                user.getRoles().add(role);
                userRepository.save(user);
            }
        });

        auditLogService.record(adminId, "ROLE_ADMIN", "APPROVE_SELLER", "SELLER", sellerId,
            Map.of("status", beforeStatus), Map.of("status", SellerStatus.VERIFIED.name()), "Seller KYC approved");
        log.info("Admin {} approved seller {}", adminId, seller.getBusinessName());
        return sellerService.getSellerById(seller.getId());
    }

    @Transactional
    public SellerProfileResponse rejectSeller(UUID adminId, UUID sellerId, String reason) {
        Seller seller = sellerRepository.findById(sellerId)
            .orElseThrow(() -> new ResourceNotFoundException("Seller", sellerId.toString()));

        String beforeStatus = seller.getStatus().name();
        seller.setStatus(SellerStatus.REJECTED);
        seller.setOnboardingStatus(OnboardingStatus.REJECTED);
        seller.setRejectionReason(reason);
        seller.setReviewedAt(java.time.Instant.now());
        seller = sellerRepository.save(seller);
        notifyUser(seller.getUserId(), com.ecommerce.marketplace.notification.model.NotificationType.SELLER_ACCOUNT,
            "Application needs changes", "Your seller application was not approved: " + reason);

        auditLogService.record(adminId, "ROLE_ADMIN", "REJECT_SELLER", "SELLER", sellerId,
            Map.of("status", beforeStatus), Map.of("status", SellerStatus.REJECTED.name()), reason);
        log.info("Admin {} rejected seller {}: {}", adminId, seller.getBusinessName(), reason);
        return sellerService.getSellerById(seller.getId());
    }

    @Transactional
    public SellerProfileResponse updateSellerStatus(UUID adminId, UUID sellerId, SellerStatus nextStatus, String reason) {
        Seller seller = sellerRepository.findById(sellerId)
            .orElseThrow(() -> new ResourceNotFoundException("Seller", sellerId.toString()));
        String beforeStatus = seller.getStatus().name();
        seller.setStatus(nextStatus);
        seller = sellerRepository.save(seller);
        auditLogService.record(adminId, "ROLE_ADMIN", "UPDATE_SELLER_STATUS", "SELLER", sellerId,
            Map.of("status", beforeStatus), Map.of("status", nextStatus.name()), reason);
        return sellerService.getSellerById(seller.getId());
    }

    @Transactional
    public SellerProfileResponse updateSellerCommission(UUID adminId, UUID sellerId, int commissionRateBps) {
        if (commissionRateBps < 0 || commissionRateBps > 5000) {
            throw new BusinessRuleException("Commission bps must be between 0 and 5000 (0% - 50%)", "INVALID_COMMISSION");
        }
        Seller seller = sellerRepository.findById(sellerId)
            .orElseThrow(() -> new ResourceNotFoundException("Seller", sellerId.toString()));
        int before = seller.getCommissionRateBps();
        seller.setCommissionRateBps(commissionRateBps);
        seller = sellerRepository.save(seller);
        auditLogService.record(adminId, "ROLE_ADMIN", "UPDATE_SELLER_COMMISSION", "SELLER", sellerId,
            Map.of("commissionRateBps", before), Map.of("commissionRateBps", commissionRateBps), null);
        return sellerService.getSellerById(seller.getId());
    }

    @Transactional
    public void verifySellerDocument(UUID adminId, UUID documentId, boolean approved, String reason) {
        SellerDocument doc = documentRepository.findById(documentId)
            .orElseThrow(() -> new ResourceNotFoundException("Seller Document", documentId.toString()));

        String beforeStatus = doc.getStatus().name();
        doc.setStatus(approved ? DocumentStatus.APPROVED : DocumentStatus.REJECTED);
        doc.setVerifiedBy(adminId);
        doc.setVerifiedAt(Instant.now());
        if (!approved) {
            doc.setRejectionReason(reason);
        } else {
            doc.setRejectionReason(null);
        }
        documentRepository.save(doc);
        auditLogService.record(adminId, "ROLE_ADMIN", approved ? "APPROVE_SELLER_DOCUMENT" : "REJECT_SELLER_DOCUMENT",
            "SELLER_DOCUMENT", documentId, Map.of("status", beforeStatus),
            Map.of("status", doc.getStatus().name()), reason);
        log.info("Admin {} verified document {}: approved={}", adminId, documentId, approved);
    }

    @Transactional
    public ProductResponse approveProduct(UUID adminId, UUID productId) {
        Product product = productRepository.findById(productId)
            .orElseThrow(() -> new ResourceNotFoundException("Product", productId.toString()));

        String beforeStatus = product.getStatus().name();
        product.setStatus(ProductStatus.APPROVED);
        product.setRejectionReason(null);
        product.setReviewedBy(adminId);
        product.setReviewedAt(Instant.now());
        product = productRepository.save(product);
        notifyUser(product.getCreatedBy(), com.ecommerce.marketplace.notification.model.NotificationType.PRODUCT_REVIEW,
            "Product approved", "\"" + product.getTitle() + "\" is approved and visible to customers.");

        auditLogService.record(adminId, "ROLE_ADMIN", "APPROVE_PRODUCT", "PRODUCT", productId,
            Map.of("status", beforeStatus), Map.of("status", ProductStatus.APPROVED.name()), null);
        log.info("Admin {} approved product {}", adminId, product.getTitle());
        return productService.getProductById(product.getId());
    }

    @Transactional
    public ProductResponse rejectProduct(UUID adminId, UUID productId, String reason) {
        Product product = productRepository.findById(productId)
            .orElseThrow(() -> new ResourceNotFoundException("Product", productId.toString()));

        String beforeStatus = product.getStatus().name();
        product.setStatus(ProductStatus.REJECTED);
        product.setRejectionReason(reason);
        product.setReviewedBy(adminId);
        product.setReviewedAt(Instant.now());
        product = productRepository.save(product);
        notifyUser(product.getCreatedBy(), com.ecommerce.marketplace.notification.model.NotificationType.PRODUCT_REVIEW,
            "Product needs changes", "\"" + product.getTitle() + "\" was not approved: " + reason);

        auditLogService.record(adminId, "ROLE_ADMIN", "REJECT_PRODUCT", "PRODUCT", productId,
            Map.of("status", beforeStatus), Map.of("status", ProductStatus.REJECTED.name()), reason);
        log.info("Admin {} rejected product {}: {}", adminId, product.getTitle(), reason);
        return productService.getProductById(product.getId());
    }

    @Transactional
    public ProductResponse updateProductStatus(UUID adminId, UUID productId, ProductStatus nextStatus, String reason) {
        Product product = productRepository.findById(productId)
            .orElseThrow(() -> new ResourceNotFoundException("Product", productId.toString()));
        String beforeStatus = product.getStatus().name();
        product.setStatus(nextStatus);
        product.setReviewedBy(adminId);
        product.setReviewedAt(Instant.now());
        if (reason != null && !reason.isBlank()) {
            product.setRejectionReason(reason);
        }
        product = productRepository.save(product);
        auditLogService.record(adminId, "ROLE_ADMIN", "UPDATE_PRODUCT_STATUS", "PRODUCT", productId,
            Map.of("status", beforeStatus), Map.of("status", nextStatus.name()), reason);
        return productService.getProductById(product.getId());
    }

    @Transactional(readOnly = true)
    public PageResponse<ProductResponse> getPendingProducts(Pageable pageable) {
        Page<Product> page = productRepository.findByStatus(ProductStatus.UNDER_REVIEW, pageable);
        List<ProductResponse> data = page.getContent().stream()
            .map(p -> productService.getProductById(p.getId()))
            .collect(Collectors.toList());
        return new PageResponse<>(data, page.getTotalElements(), null, page.hasNext());
    }

    @Transactional(readOnly = true)
    public PageResponse<ProductResponse> getAdminProducts(
            ProductStatus status, UUID categoryId, UUID brandId, String search, Pageable pageable) {
        String normalizedSearch = normalizeSearch(search);
        Page<Product> page = productRepository.searchAdminProducts(status, categoryId, brandId, normalizedSearch, pageable);
        List<ProductResponse> data = page.getContent().stream()
            .map(p -> productService.getProductById(p.getId()))
            .collect(Collectors.toList());
        return new PageResponse<>(data, page.getTotalElements(), null, page.hasNext());
    }

    @Transactional(readOnly = true)
    public PageResponse<SellerProfileResponse> getSellers(SellerStatus status, Pageable pageable) {
        return getSellers(status, null, pageable);
    }

    @Transactional(readOnly = true)
    public PageResponse<SellerProfileResponse> getSellers(SellerStatus status, String search, Pageable pageable) {
        String normalizedSearch = normalizeSearch(search);
        Page<Seller> page = normalizedSearch != null
            ? sellerRepository.searchAdminSellers(status, normalizedSearch, pageable)
            : (status != null ? sellerRepository.findByStatus(status, pageable) : sellerRepository.findAll(pageable));

        List<SellerProfileResponse> data = page.getContent().stream()
            .map(s -> sellerService.getSellerById(s.getId()))
            .collect(Collectors.toList());
        return new PageResponse<>(data, page.getTotalElements(), null, page.hasNext());
    }

    @Transactional(readOnly = true)
    public AdminSellerDetailResponse getSellerDetail(UUID sellerId) {
        SellerProfileResponse profile = sellerService.getSellerById(sellerId);
        var documents = sellerService.getDocuments(sellerId);
        var bankAccounts = sellerService.getBankAccounts(sellerId);
        long listingCount = listingRepository.findBySellerId(sellerId).size();
        return AdminSellerDetailResponse.builder()
            .seller(profile)
            .documents(documents)
            .bankAccounts(bankAccounts)
            .productCount(listingCount)
            .build();
    }

    @Transactional(readOnly = true)
    public AdminMetricsOverviewResponse getPlatformMetrics() {
        long gmvPaisa = orderRepository.sumTotalPaisaByStatusIn(GMV_STATUSES);
        long totalOrders = orderRepository.count();

        Map<String, Long> ordersByStatus = new LinkedHashMap<>();
        for (Object[] row : orderRepository.countGroupedByStatus()) {
            if (row[0] != null && row[1] != null) {
                ordersByStatus.put(row[0].toString(), ((Number) row[1]).longValue());
            }
        }

        long pendingOrders = ordersByStatus.getOrDefault(OrderStatus.CREATED.name(), 0L)
            + ordersByStatus.getOrDefault(OrderStatus.PAYMENT_PENDING.name(), 0L)
            + ordersByStatus.getOrDefault(OrderStatus.PAID.name(), 0L)
            + ordersByStatus.getOrDefault(OrderStatus.PROCESSING.name(), 0L);
        long completedOrders = ordersByStatus.getOrDefault(OrderStatus.DELIVERED.name(), 0L);
        long cancelledOrders = ordersByStatus.getOrDefault(OrderStatus.CANCELLED.name(), 0L);

        long totalSellers = sellerRepository.count();
        long verifiedSellers = sellerRepository.countByStatus(SellerStatus.VERIFIED);
        long pendingSellers = sellerRepository.countByStatusIn(List.of(SellerStatus.REGISTERED, SellerStatus.UNDER_REVIEW));

        long totalProducts = productRepository.count();
        long approvedProducts = productRepository.countByStatus(ProductStatus.APPROVED);
        long pendingProducts = productRepository.countByStatusIn(List.of(ProductStatus.UNDER_REVIEW, ProductStatus.DRAFT));

        long totalCustomers = userRepository.countByUserType(UserType.CUSTOMER);
        if (totalCustomers == 0L) {
            totalCustomers = userRepository.count();
        }

        long openTickets = ticketRepository.countByStatus(TicketStatus.OPEN);
        long escalatedTickets = ticketRepository.countByIsEscalatedTrue();
        long totalReturns = returnRequestRepository.count();

        long capturedPaymentsCount = paymentIntentRepository.countByStatus(PaymentStatus.CAPTURED);
        long capturedPaymentsPaisa = paymentIntentRepository.sumAmountPaisaByStatus(PaymentStatus.CAPTURED);
        long failedPaymentsCount = paymentIntentRepository.countByStatus(PaymentStatus.FAILED);
        long pendingPaymentsCount = paymentIntentRepository.countByStatus(PaymentStatus.CREATED)
            + paymentIntentRepository.countByStatus(PaymentStatus.AUTHORIZED);

        long totalRefundsCount = refundRepository.count();
        long totalRefundsPaisa = refundRepository.sumAmountPaisaByStatus(RefundStatus.PROCESSED);

        long lowStockCount = inventoryRepository.countLowStock();
        long outOfStockCount = inventoryRepository.countOutOfStock();

        List<AdminOrderResponse> recentOrders = getAllOrders(null, null, null, null, null,
            PageRequest.of(0, 6, Sort.by(Sort.Direction.DESC, "createdAt"))).getData();

        List<AdminAuditLogResponse> recentActivities = auditLogRepository
            .findAll(PageRequest.of(0, 8, Sort.by(Sort.Direction.DESC, "createdAt")))
            .getContent().stream()
            .map(this::toAuditLogResponse)
            .toList();

        return AdminMetricsOverviewResponse.builder()
            .gmvPaisa(gmvPaisa)
            .totalOrders(totalOrders)
            .pendingOrders(pendingOrders)
            .completedOrders(completedOrders)
            .cancelledOrders(cancelledOrders)
            .ordersByStatus(ordersByStatus)
            .totalSellers(totalSellers)
            .verifiedSellers(verifiedSellers)
            .pendingSellers(pendingSellers)
            .totalProducts(totalProducts)
            .approvedProducts(approvedProducts)
            .pendingProducts(pendingProducts)
            .totalCustomers(totalCustomers)
            .openTickets(openTickets)
            .escalatedTickets(escalatedTickets)
            .totalReturns(totalReturns)
            .capturedPaymentsCount(capturedPaymentsCount)
            .capturedPaymentsPaisa(capturedPaymentsPaisa)
            .failedPaymentsCount(failedPaymentsCount)
            .pendingPaymentsCount(pendingPaymentsCount)
            .totalRefundsCount(totalRefundsCount)
            .totalRefundsPaisa(totalRefundsPaisa)
            .lowStockCount(lowStockCount)
            .outOfStockCount(outOfStockCount)
            .recentOrders(recentOrders)
            .recentActivities(recentActivities)
            .build();
    }

    @Transactional(readOnly = true)
    public AdminAnalyticsResponse getAnalytics(Instant from, Instant to) {
        Instant effectiveTo = to != null ? to : Instant.now();
        Instant effectiveFrom = from != null ? from : effectiveTo.minus(30, ChronoUnit.DAYS);

        List<Order> orders = orderRepository.findOrdersInRange(effectiveFrom, effectiveTo);

        long grossSales = 0L;
        long totalDiscounts = 0L;
        long totalTax = 0L;
        long totalShipping = 0L;
        long validOrderCount = 0L;

        Map<String, Long> ordersByStatus = new LinkedHashMap<>();
        Map<LocalDate, long[]> dailyBuckets = new TreeMap<>();
        Map<String, long[]> productStats = new HashMap<>();
        Map<UUID, long[]> sellerStats = new HashMap<>();

        for (Order o : orders) {
            String statusKey = o.getStatus().name();
            ordersByStatus.merge(statusKey, 1L, Long::sum);

            boolean isCountableRevenue = GMV_STATUSES.contains(o.getStatus());
            if (isCountableRevenue) {
                long total = o.getTotalPaisa() != null ? o.getTotalPaisa() : 0L;
                grossSales += total;
                totalDiscounts += o.getDiscountPaisa() != null ? o.getDiscountPaisa() : 0L;
                totalTax += o.getTaxPaisa() != null ? o.getTaxPaisa() : 0L;
                totalShipping += o.getShippingPaisa() != null ? o.getShippingPaisa() : 0L;
                validOrderCount++;

                LocalDate day = (o.getCreatedAt() != null ? o.getCreatedAt() : Instant.now())
                    .atZone(ZoneOffset.UTC).toLocalDate();
                long[] bucket = dailyBuckets.computeIfAbsent(day, k -> new long[2]);
                bucket[0] += total;
                bucket[1] += 1;

                if (o.getItems() != null) {
                    for (OrderItem item : o.getItems()) {
                        String sku = extractSnapshotField(item.getProductSnapshot(), "sku", "SKU");
                        String title = extractSnapshotField(item.getProductSnapshot(), "title", "Product");
                        long itemTotal = item.getTotalPaisa() != null ? item.getTotalPaisa() : 0L;
                        long qty = item.getQty() != null ? item.getQty() : 0L;

                        String prodKey = sku + "||" + title;
                        long[] pStat = productStats.computeIfAbsent(prodKey, k -> new long[2]);
                        pStat[0] += qty;
                        pStat[1] += itemTotal;

                        if (item.getSellerId() != null) {
                            long[] sStat = sellerStats.computeIfAbsent(item.getSellerId(), k -> new long[2]);
                            sStat[0] += 1;
                            sStat[1] += itemTotal;
                        }
                    }
                }
            }
        }

        long totalRefundsPaisa = refundRepository.sumAmountPaisaByStatus(RefundStatus.PROCESSED);
        long netSales = Math.max(0L, grossSales - totalRefundsPaisa);
        double aov = validOrderCount > 0 ? (double) grossSales / validOrderCount : 0.0;
        long newCustomers = userRepository.countByCreatedAtBetween(effectiveFrom, effectiveTo);

        List<AdminAnalyticsResponse.TimeSeriesPoint> revenueTrend = dailyBuckets.entrySet().stream()
            .map(e -> AdminAnalyticsResponse.TimeSeriesPoint.builder()
                .date(e.getKey().toString())
                .revenuePaisa(e.getValue()[0])
                .orderCount(e.getValue()[1])
                .build())
            .toList();

        List<AdminAnalyticsResponse.TopProductMetric> topProducts = productStats.entrySet().stream()
            .sorted((a, b) -> Long.compare(b.getValue()[1], a.getValue()[1]))
            .limit(8)
            .map(e -> {
                String[] parts = e.getKey().split("\\|\\|", 2);
                return AdminAnalyticsResponse.TopProductMetric.builder()
                    .sku(parts[0])
                    .title(parts.length > 1 ? parts[1] : "Product")
                    .unitsSold(e.getValue()[0])
                    .revenuePaisa(e.getValue()[1])
                    .build();
            })
            .toList();

        Map<UUID, Seller> sellerMap = sellerStats.isEmpty() ? Map.of() :
            sellerRepository.findAllById(sellerStats.keySet()).stream()
                .collect(Collectors.toMap(Seller::getId, Function.identity()));

        List<AdminAnalyticsResponse.TopSellerMetric> topSellers = sellerStats.entrySet().stream()
            .sorted((a, b) -> Long.compare(b.getValue()[1], a.getValue()[1]))
            .limit(8)
            .map(e -> {
                Seller seller = sellerMap.get(e.getKey());
                return AdminAnalyticsResponse.TopSellerMetric.builder()
                    .sellerId(e.getKey().toString())
                    .businessName(seller != null ? seller.getBusinessName() : "Seller")
                    .orderItemsCount(e.getValue()[0])
                    .revenuePaisa(e.getValue()[1])
                    .build();
            })
            .toList();

        Map<String, Long> paymentsByStatus = new LinkedHashMap<>();
        for (PaymentStatus ps : PaymentStatus.values()) {
            long c = paymentIntentRepository.countByStatus(ps);
            if (c > 0) {
                paymentsByStatus.put(ps.name(), c);
            }
        }

        return AdminAnalyticsResponse.builder()
            .grossSalesPaisa(grossSales)
            .netSalesPaisa(netSales)
            .totalDiscountsPaisa(totalDiscounts)
            .totalTaxPaisa(totalTax)
            .totalShippingPaisa(totalShipping)
            .totalRefundsPaisa(totalRefundsPaisa)
            .totalOrders((long) orders.size())
            .newCustomers(newCustomers)
            .averageOrderValuePaisa(aov)
            .revenueTrend(revenueTrend)
            .ordersByStatus(ordersByStatus)
            .paymentsByStatus(paymentsByStatus)
            .topProducts(topProducts)
            .topSellers(topSellers)
            .lowStockCount(inventoryRepository.countLowStock())
            .outOfStockCount(inventoryRepository.countOutOfStock())
            .build();
    }

    @Transactional(readOnly = true)
    public PageResponse<AdminOrderResponse> getAllOrders(OrderStatus status, Pageable pageable) {
        return getAllOrders(status, null, null, null, null, pageable);
    }

    @Transactional(readOnly = true)
    public PageResponse<AdminOrderResponse> getAllOrders(
            OrderStatus status, UUID customerId, Instant from, Instant to, String search, Pageable pageable) {
        String normalizedSearch = normalizeSearch(search);
        Page<Order> page = (customerId != null || from != null || to != null || normalizedSearch != null)
            ? orderRepository.searchAdminOrders(status, customerId, from, to, normalizedSearch, pageable)
            : (status != null ? orderRepository.findByStatus(status, pageable) : orderRepository.findAll(pageable));

        Set<UUID> customerIds = page.getContent().stream()
            .map(Order::getCustomerId)
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());
        Map<UUID, User> userMap = customerIds.isEmpty() ? Map.of() :
            userRepository.findAllById(customerIds).stream()
                .collect(Collectors.toMap(User::getId, Function.identity()));

        Instant slaCutoff = Instant.now().minusSeconds(86400);
        List<AdminOrderResponse> data = page.getContent().stream()
            .map(o -> {
                User u = userMap.get(o.getCustomerId());
                String customerName = u != null
                    ? (u.getName() != null ? u.getName() : "Customer " + u.getPhone())
                    : "Customer";
                String customerEmail = u != null && u.getEmail() != null ? u.getEmail() : "";
                String sla = "ON_TRACK";
                if ((o.getStatus() == OrderStatus.PROCESSING || o.getStatus() == OrderStatus.PAID)
                        && o.getCreatedAt() != null && o.getCreatedAt().isBefore(slaCutoff)) {
                    sla = "SLA_WARNING";
                }
                return AdminOrderResponse.builder()
                    .id(o.getId())
                    .orderNumber(o.getOrderNumber())
                    .customerId(o.getCustomerId())
                    .customerName(customerName)
                    .customerEmail(customerEmail)
                    .amountPaisa(o.getTotalPaisa())
                    .status(o.getStatus())
                    .slaStatus(sla)
                    .itemCount(o.getItems() != null ? o.getItems().size() : 0)
                    .createdAt(o.getCreatedAt())
                    .build();
            })
            .collect(Collectors.toList());

        return new PageResponse<>(data, page.getTotalElements(), null, page.hasNext());
    }

    @Transactional(readOnly = true)
    public AdminOrderDetailResponse getOrderDetail(UUID orderId) {
        OrderResponse order = orderService.getOrderById(orderId);
        User customer = order.getCustomerId() != null ? userRepository.findById(order.getCustomerId()).orElse(null) : null;

        List<AdminPaymentResponse> payments = paymentIntentRepository.findByOrderId(orderId).stream()
            .map(this::toAdminPaymentResponse)
            .toList();

        List<AdminRefundResponse> refunds = refundRepository.findByOrderId(orderId).stream()
            .map(this::toAdminRefundResponse)
            .toList();

        List<ShipmentResponse> shipments = shipmentRepository.findByOrderId(orderId).stream()
            .map(shipmentService::toResponse)
            .toList();

        return AdminOrderDetailResponse.builder()
            .order(order)
            .customerName(customer != null ? customer.getName() : "Customer")
            .customerEmail(customer != null ? customer.getEmail() : null)
            .customerPhone(customer != null ? customer.getPhone() : null)
            .payments(payments)
            .refunds(refunds)
            .shipments(shipments)
            .build();
    }

    @Transactional
    public OrderResponse adminCancelOrder(UUID adminId, UUID orderId, String reason) {
        OrderResponse updated = orderService.adminUpdateOrderStatus(adminId, orderId, OrderStatus.CANCELLED, reason);
        auditLogService.record(adminId, "ROLE_ADMIN", "CANCEL_ORDER", "ORDER", orderId,
            null, Map.of("status", OrderStatus.CANCELLED.name()), reason);
        return updated;
    }

    @Transactional(readOnly = true)
    public PageResponse<CustomerAccountResponse> getCustomers(Pageable pageable) {
        return getCustomers(null, null, pageable);
    }

    @Transactional(readOnly = true)
    public PageResponse<CustomerAccountResponse> getCustomers(UserStatus status, String search, Pageable pageable) {
        String normalizedSearch = normalizeSearch(search);
        Page<User> page = (status != null || normalizedSearch != null)
            ? userRepository.searchUsers(status, UserType.CUSTOMER, normalizedSearch, pageable)
            : userRepository.searchUsers(null, UserType.CUSTOMER, null, pageable);

        List<UUID> ids = page.getContent().stream().map(User::getId).toList();
        Map<UUID, long[]> statsMap = new HashMap<>();
        if (!ids.isEmpty()) {
            for (Object[] row : orderRepository.summarizeCustomerOrderStats(ids)) {
                UUID custId = (UUID) row[0];
                long count = ((Number) row[1]).longValue();
                long spent = ((Number) row[2]).longValue();
                statsMap.put(custId, new long[]{count, spent});
            }
        }

        List<CustomerAccountResponse> data = page.getContent().stream()
            .map(u -> {
                long[] st = statsMap.getOrDefault(u.getId(), new long[]{0L, 0L});
                return CustomerAccountResponse.builder()
                    .id(u.getId())
                    .name(u.getName() != null ? u.getName() : "Customer (" + u.getPhone() + ")")
                    .email(u.getEmail())
                    .phone(u.getPhone())
                    .status(u.getStatus())
                    .totalOrders(st[0])
                    .totalSpentPaisa(st[1])
                    .registeredAt(u.getCreatedAt())
                    .build();
            })
            .collect(Collectors.toList());

        return new PageResponse<>(data, page.getTotalElements(), null, page.hasNext());
    }

    @Transactional(readOnly = true)
    public AdminCustomerDetailResponse getCustomerDetail(UUID customerId) {
        User u = userRepository.findById(customerId)
            .orElseThrow(() -> new ResourceNotFoundException("Customer", customerId.toString()));

        List<UserAddress> addresses = addressRepository.findByUserIdOrderByCreatedAtDesc(customerId);
        List<OrderResponse> recentOrders = orderRepository
            .findByCustomerIdOrderByCreatedAtDesc(customerId, PageRequest.of(0, 10))
            .getContent().stream()
            .map(orderService::toOrderResponse)
            .toList();

        long totalOrders = 0L;
        long totalSpent = 0L;
        for (Object[] row : orderRepository.summarizeCustomerOrderStats(List.of(customerId))) {
            totalOrders = ((Number) row[1]).longValue();
            totalSpent = ((Number) row[2]).longValue();
        }

        CustomerAccountResponse summary = CustomerAccountResponse.builder()
            .id(u.getId())
            .name(u.getName() != null ? u.getName() : "Customer (" + u.getPhone() + ")")
            .email(u.getEmail())
            .phone(u.getPhone())
            .status(u.getStatus())
            .totalOrders(totalOrders)
            .totalSpentPaisa(totalSpent)
            .registeredAt(u.getCreatedAt())
            .build();

        return AdminCustomerDetailResponse.builder()
            .customer(summary)
            .addresses(addresses)
            .recentOrders(recentOrders)
            .build();
    }

    @Transactional
    public CustomerAccountResponse updateCustomerStatus(UUID customerId, String statusStr) {
        return updateCustomerStatus(null, customerId, statusStr);
    }

    @Transactional
    public CustomerAccountResponse updateCustomerStatus(UUID adminId, UUID customerId, String statusStr) {
        User user = userRepository.findById(customerId)
            .orElseThrow(() -> new ResourceNotFoundException("Customer", customerId.toString()));

        String beforeStatus = user.getStatus().name();
        if (statusStr != null) {
            try {
                user.setStatus(UserStatus.valueOf(statusStr.toUpperCase()));
            } catch (IllegalArgumentException e) {
                user.setStatus("ACTIVE".equalsIgnoreCase(statusStr) ? UserStatus.ACTIVE : UserStatus.SUSPENDED);
            }
        }
        user = userRepository.save(user);

        if (adminId != null) {
            auditLogService.record(adminId, "ROLE_ADMIN", "UPDATE_CUSTOMER_STATUS", "USER", customerId,
                Map.of("status", beforeStatus), Map.of("status", user.getStatus().name()), null);
        }

        long totalOrders = 0L;
        long totalSpent = 0L;
        for (Object[] row : orderRepository.summarizeCustomerOrderStats(List.of(customerId))) {
            totalOrders = ((Number) row[1]).longValue();
            totalSpent = ((Number) row[2]).longValue();
        }

        return CustomerAccountResponse.builder()
            .id(user.getId())
            .name(user.getName())
            .email(user.getEmail())
            .phone(user.getPhone())
            .status(user.getStatus())
            .totalOrders(totalOrders)
            .totalSpentPaisa(totalSpent)
            .registeredAt(user.getCreatedAt())
            .build();
    }

    @Transactional(readOnly = true)
    public PageResponse<AdminLedgerEntryResponse> getFinanceLedger(Pageable pageable) {
        var page = ledgerEntryRepository.findAll(pageable);
        List<AdminLedgerEntryResponse> data = page.getContent().stream()
            .map(e -> AdminLedgerEntryResponse.builder()
                .id(e.getId())
                .transactionId(e.getTransactionId())
                .entryType(e.getEntryType() != null ? e.getEntryType().name() : "ENTRY")
                .amountPaisa(e.getAmountPaisa())
                .referenceType(e.getReferenceType())
                .referenceId(e.getReferenceId())
                .description(e.getDescription())
                .timestamp(e.getCreatedAt())
                .build())
            .collect(Collectors.toList());

        return new PageResponse<>(data, page.getTotalElements(), null, page.hasNext());
    }

    public AdminPaymentResponse toAdminPaymentResponse(PaymentIntent p) {
        return AdminPaymentResponse.builder()
            .id(p.getId())
            .orderId(p.getOrderId())
            .amountPaisa(p.getAmountPaisa())
            .currency(p.getCurrency())
            .method(p.getMethod())
            .status(p.getStatus())
            .razorpayOrderId(p.getRazorpayOrderId())
            .razorpayPaymentId(p.getRazorpayPaymentId())
            .failureReason(p.getFailureReason())
            .authorizedAt(p.getAuthorizedAt())
            .capturedAt(p.getCapturedAt())
            .createdAt(p.getCreatedAt())
            .build();
    }

    public AdminRefundResponse toAdminRefundResponse(Refund r) {
        return AdminRefundResponse.builder()
            .id(r.getId())
            .paymentIntentId(r.getPaymentIntentId())
            .orderId(r.getOrderId())
            .orderItemId(r.getOrderItemId())
            .amountPaisa(r.getAmountPaisa())
            .reason(r.getReason())
            .status(r.getStatus())
            .razorpayRefundId(r.getRazorpayRefundId())
            .initiatedBy(r.getInitiatedBy())
            .initiatedAt(r.getInitiatedAt())
            .completedAt(r.getCompletedAt())
            .build();
    }

    public AdminAuditLogResponse toAuditLogResponse(AuditLog a) {
        return AdminAuditLogResponse.builder()
            .id(a.getId())
            .actorId(a.getActorId())
            .actorRole(a.getActorRole())
            .action(a.getAction())
            .targetType(a.getTargetType())
            .targetId(a.getTargetId())
            .beforeState(a.getBeforeState())
            .afterState(a.getAfterState())
            .reason(a.getReason())
            .ipAddress(a.getIpAddress())
            .correlationId(a.getCorrelationId())
            .createdAt(a.getCreatedAt())
            .build();
    }

    private String normalizeSearch(String search) {
        return (search == null || search.isBlank()) ? null : search.trim();
    }

    private String extractSnapshotField(String snapshot, String field, String fallback) {
        if (snapshot == null || snapshot.isBlank()) {
            return fallback;
        }
        try {
            return objectMapper.readTree(snapshot).path(field).asText(fallback);
        } catch (Exception e) {
            return fallback;
        }
    }
}
