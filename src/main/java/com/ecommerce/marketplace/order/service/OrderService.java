package com.ecommerce.marketplace.order.service;

import com.ecommerce.marketplace.cart.dto.CartItemResponse;
import com.ecommerce.marketplace.cart.dto.CartResponse;
import com.ecommerce.marketplace.cart.service.CartService;
import com.ecommerce.marketplace.catalog.model.SellerListing;
import com.ecommerce.marketplace.catalog.repository.SellerListingRepository;
import com.ecommerce.marketplace.common.dto.PageResponse;
import com.ecommerce.marketplace.common.exception.BusinessRuleException;
import com.ecommerce.marketplace.common.exception.ResourceNotFoundException;
import com.ecommerce.marketplace.identity.model.UserAddress;
import com.ecommerce.marketplace.identity.repository.UserAddressRepository;
import com.ecommerce.marketplace.inventory.dto.ReservationResponse;
import com.ecommerce.marketplace.inventory.dto.ReserveStockRequest;
import com.ecommerce.marketplace.inventory.model.InventoryReservation;
import com.ecommerce.marketplace.inventory.repository.InventoryReservationRepository;
import com.ecommerce.marketplace.inventory.service.InventoryService;
import com.ecommerce.marketplace.order.dto.*;
import com.ecommerce.marketplace.order.model.Order;
import com.ecommerce.marketplace.order.model.OrderItem;
import com.ecommerce.marketplace.order.model.OrderItemStatus;
import com.ecommerce.marketplace.order.model.OrderStatus;
import com.ecommerce.marketplace.order.repository.OrderItemRepository;
import com.ecommerce.marketplace.order.repository.OrderRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class OrderService {

    private final OrderRepository orderRepository;
    private final OrderItemRepository orderItemRepository;
    private final CartService cartService;
    private final InventoryService inventoryService;
    private final InventoryReservationRepository reservationRepository;
    private final UserAddressRepository addressRepository;
    private final SellerListingRepository listingRepository;
    private final ObjectMapper objectMapper;
    private final com.ecommerce.marketplace.promotion.service.PromotionService promotionService;
    private final com.ecommerce.marketplace.notification.service.NotificationHub notificationHub;
    private final com.ecommerce.marketplace.inventory.repository.InventoryRepository inventoryRepository;
    private final com.ecommerce.marketplace.warehouse.repository.WarehouseRepository warehouseRepository;
    private final com.ecommerce.marketplace.warehouse.repository.PicklistItemRepository picklistItemRepository;
    private final com.ecommerce.marketplace.wms.service.WarehouseShipmentService warehouseShipmentService;
    private final com.ecommerce.marketplace.fulfilment.service.FulfilmentService fulfilmentService;
    private final com.ecommerce.marketplace.fulfilment.service.StatusTransitionPolicy transitionPolicy;

    /** Tax (18% GST on subtotal - discount), shipping (free from Rs. 500) and total, in paisa. Single source for checkout. */
    static long[] computeTotals(long subtotal, long discount) {
        long taxableAmount = Math.max(0, subtotal - discount);
        long tax = (long) (taxableAmount * 0.18);
        long shipping = subtotal >= 50000L ? 0L : 4900L;
        return new long[]{tax, shipping, taxableAmount + tax + shipping};
    }

    /**
     * Server-calculated checkout summary for the caller's own cart; the coupon is checked but not consumed.
     * Deliberately not @Transactional: an invalid coupon throws inside PromotionService's transaction, and sharing one
     * outer transaction would mark it rollback-only and turn a "coupon not valid" answer into a 500.
     */
    public com.ecommerce.marketplace.order.dto.CheckoutPreviewResponse previewCheckout(UUID customerId, String couponCode) {
        CartResponse cart = cartService.getCartDetails(customerId);
        if (cart.getItems() == null || cart.getItems().isEmpty()) {
            throw new BusinessRuleException("Your cart is empty", "CART_EMPTY");
        }
        long subtotal = cart.getSubtotalPaisa();
        long discount = 0;
        String couponMessage = null;
        String applied = null;
        if (couponCode != null && !couponCode.isBlank()) {
            try {
                discount = promotionService.validateAndCalculateDiscount(couponCode.trim(), customerId, subtotal);
                applied = couponCode.trim().toUpperCase();
            } catch (BusinessRuleException | ResourceNotFoundException e) {
                couponMessage = e.getMessage();
            }
        }
        long[] t = computeTotals(subtotal, discount);
        boolean purchasable = cart.getItems().stream()
            .allMatch(i -> Boolean.TRUE.equals(i.getInStock()) && i.getAvailableQty() != null && i.getQty() <= i.getAvailableQty());
        return com.ecommerce.marketplace.order.dto.CheckoutPreviewResponse.builder()
            .items(cart.getItems()).itemCount(cart.getItemCount())
            .subtotalPaisa(subtotal).discountPaisa(discount).taxPaisa(t[0]).shippingPaisa(t[1]).totalPaisa(t[2])
            .couponCode(applied).couponMessage(couponMessage).purchasable(purchasable)
            .build();
    }

    @Transactional
    public OrderResponse createOrderFromCart(UUID customerId, CreateOrderRequest request) {
        // Idempotency check
        var existingOrder = orderRepository.findByIdempotencyKey(request.getIdempotencyKey());
        if (existingOrder.isPresent()) {
            if (!existingOrder.get().getCustomerId().equals(customerId)) {
                throw new BusinessRuleException("Idempotency key already used", "IDEMPOTENCY_CONFLICT");
            }
            return toOrderResponse(existingOrder.get());
        }

        // Validate shipping address
        UserAddress address = addressRepository.findByIdAndUserId(request.getAddressId(), customerId)
            .orElseThrow(() -> new ResourceNotFoundException("Shipping Address", request.getAddressId().toString()));

        String addressJson;
        try {
            addressJson = objectMapper.writeValueAsString(address);
        } catch (Exception e) {
            addressJson = "{\"city\":\"" + address.getCity() + "\",\"pincode\":\"" + address.getPincode() + "\"}";
        }

        // Fetch and validate active cart
        CartResponse cart = cartService.getCartDetails(customerId);
        if (cart.getItems() == null || cart.getItems().isEmpty()) {
            throw new BusinessRuleException("Cannot checkout with an empty cart", "CART_EMPTY");
        }

        // Verify stock and reserve for each item
        List<ReservationResponse> reservations = new ArrayList<>();
        for (CartItemResponse item : cart.getItems()) {
            if (!Boolean.TRUE.equals(item.getInStock())) {
                throw new BusinessRuleException("Item " + item.getProductTitle() + " is out of stock", "OUT_OF_STOCK");
            }

            SellerListing listing = listingRepository.findById(item.getSellerListingId())
                .orElseThrow(() -> new ResourceNotFoundException("Listing", item.getSellerListingId().toString()));

            UUID reservationKey = UUID.randomUUID();
            ReserveStockRequest reserveReq = ReserveStockRequest.builder()
                .variantId(item.getVariantId())
                .sellerId(listing.getSellerId())
                .qty(item.getQty())
                .reservationKey(reservationKey)
                .build();

            ReservationResponse res = inventoryService.reserveStock(reserveReq);
            reservations.add(res);
        }

        // Calculate totals
        long subtotal = cart.getSubtotalPaisa();
        long discount = 0L;
        if (request.getCouponCode() != null && !request.getCouponCode().isBlank()) {
            discount = promotionService.validateAndCalculateDiscount(request.getCouponCode(), customerId, subtotal);
        }
        long[] t = computeTotals(subtotal, discount);
        long tax = t[0];
        long shipping = t[1];
        long total = t[2];

        String orderNumber = generateOrderNumber();

        Order order = Order.builder()
            .orderNumber(orderNumber)
            .customerId(customerId)
            .status(OrderStatus.CREATED)
            .shippingAddressSnapshot(addressJson)
            .subtotalPaisa(subtotal)
            .discountPaisa(discount)
            .taxPaisa(tax)
            .shippingPaisa(shipping)
            .totalPaisa(total)
            .couponCode(request.getCouponCode())
            .notes(request.getNotes())
            .idempotencyKey(request.getIdempotencyKey())
            .build();

        order = orderRepository.save(order);

        // Create OrderItems linked to reservations
        int idx = 0;
        for (CartItemResponse item : cart.getItems()) {
            SellerListing listing = listingRepository.findById(item.getSellerListingId()).orElseThrow();
            ReservationResponse res = reservations.get(idx++);

            OrderItem orderItem = OrderItem.builder()
                .order(order)
                .variantId(item.getVariantId())
                .sellerId(listing.getSellerId())
                .sellerListingId(item.getSellerListingId())
                .productSnapshot("{\"title\":\"" + item.getProductTitle() + "\",\"sku\":\"" + item.getSku() + "\"}")
                .qty(item.getQty())
                .unitPricePaisa(item.getUnitPricePaisa())
                .mrpPaisa(item.getMrpPaisa())
                .discountPaisa(Math.max(0, item.getMrpPaisa() - item.getUnitPricePaisa()) * item.getQty())
                .taxPaisa((long) (item.getSubtotalPaisa() * 0.18))
                .totalPaisa(item.getSubtotalPaisa() + (long)(item.getSubtotalPaisa() * 0.18))
                .status(OrderItemStatus.CREATED)
                .reservationId(res.getReservationId())
                // stock held in a real warehouse is picked/packed/shipped by that warehouse's staff
                .fulfillmentWarehouseId(res.getInventoryId() == null ? null : inventoryRepository.findById(res.getInventoryId())
                    .map(com.ecommerce.marketplace.inventory.model.Inventory::getWarehouseId)
                    .filter(warehouseRepository::existsById).orElse(null))
                .build();

            order.getItems().add(orderItem);
        }

        order = orderRepository.save(order);

        if (discount > 0 && request.getCouponCode() != null) {
            promotionService.recordCouponUsage(request.getCouponCode(), customerId, order.getId(), discount);
        }

        // Clear cart now that order is formed
        cartService.clearCart(customerId);

        try {
            notificationHub.dispatchOrderPlaced(
                customerId,
                null,
                order.getOrderNumber(),
                java.math.BigDecimal.valueOf(total).divide(java.math.BigDecimal.valueOf(100), 2, java.math.RoundingMode.HALF_UP)
            );
        } catch (Exception e) {
            log.warn("Failed to dispatch order notification for order {}: {}", order.getOrderNumber(), e.getMessage());
        }

        return toOrderResponse(order);
    }

    @Transactional(readOnly = true)
    public OrderResponse getOrderById(UUID orderId) {
        Order order = orderRepository.findById(orderId)
            .orElseThrow(() -> new ResourceNotFoundException("Order", orderId.toString()));
        return toOrderResponse(order);
    }

    @Transactional(readOnly = true)
    public OrderResponse getOrderByNumber(String orderNumber) {
        Order order = orderRepository.findByOrderNumber(orderNumber)
            .orElseThrow(() -> new ResourceNotFoundException("Order", orderNumber));
        return toOrderResponse(order);
    }

    @Transactional(readOnly = true)
    public PageResponse<OrderResponse> getCustomerOrders(UUID customerId, Pageable pageable) {
        Page<Order> page = orderRepository.findByCustomerIdOrderByCreatedAtDesc(customerId, pageable);
        List<OrderResponse> data = page.getContent().stream()
            .map(this::toOrderResponse)
            .collect(Collectors.toList());
        return new PageResponse<>(data, page.getTotalElements(), null, page.hasNext());
    }

    @Transactional
    public OrderResponse updateOrderStatus(UUID orderId, OrderStatus nextStatus) {
        return updateOrderStatus(orderId, nextStatus, com.ecommerce.marketplace.fulfilment.service.FulfilmentService.Actor.SYSTEM, null);
    }

    /**
     * Admin override (reason required). Fulfilment statuses cascade to items and shipments through the transition
     * policy; payment-side statuses (PAID, REFUNDED) keep the payment flow's handling.
     */
    @Transactional
    public OrderResponse adminUpdateOrderStatus(UUID adminId, UUID orderId, OrderStatus nextStatus, String reason) {
        if (reason == null || reason.isBlank() || reason.trim().length() < 3) {
            throw new com.ecommerce.marketplace.common.exception.RequestValidationException("Give a reason (at least 3 characters)", "REASON_REQUIRED");
        }
        if (nextStatus == OrderStatus.CANCELLED || nextStatus == OrderStatus.PROCESSING
            || nextStatus == OrderStatus.SHIPPED || nextStatus == OrderStatus.DELIVERED) {
            return toOrderResponse(fulfilmentService.adminOverrideOrder(adminId, orderId, nextStatus, reason.trim()));
        }
        return updateOrderStatus(orderId, nextStatus, new com.ecommerce.marketplace.fulfilment.service.FulfilmentService.Actor(adminId, com.ecommerce.marketplace.fulfilment.model.ActorRole.ADMIN), reason.trim());
    }

    @Transactional
    public OrderResponse updateOrderStatus(UUID orderId, OrderStatus nextStatus, com.ecommerce.marketplace.fulfilment.service.FulfilmentService.Actor actor, String reason) {
        Order order = orderRepository.findById(orderId)
            .orElseThrow(() -> new ResourceNotFoundException("Order", orderId.toString()));

        if (!order.getStatus().canTransitionTo(nextStatus)) {
            throw new BusinessRuleException(
                "Invalid state transition from " + order.getStatus() + " to " + nextStatus,
                "INVALID_STATE_TRANSITION"
            );
        }

        // Handle inventory confirmation or release
        if (nextStatus == OrderStatus.PAID) {
            confirmOrderInventory(order);
        } else if (nextStatus == OrderStatus.CANCELLED) {
            releaseOrderInventory(order);
        }

        OrderStatus previous = order.getStatus();
        order.setStatus(nextStatus);
        order = orderRepository.saveAndFlush(order);
        fulfilmentService.recordOrder(order.getId(), previous, nextStatus, actor, reason);
        if (nextStatus == OrderStatus.PAID) {
            // payment succeeded: warehouse-fulfilled items get their shipments now (idempotent)
            warehouseShipmentService.createForOrder(order.getId());
        }
        return toOrderResponse(order);
    }

    @Transactional
    public OrderResponse cancelOrder(UUID customerId, UUID orderId, String reason) {
        // allowed until anything ships; a paid order is refunded in full (see FulfilmentService#customerCancel)
        return toOrderResponse(fulfilmentService.customerCancel(customerId, orderId, reason));
    }

    private void confirmOrderInventory(Order order) {
        for (OrderItem item : order.getItems()) {
            if (item.getReservationId() != null) {
                reservationRepository.findById(item.getReservationId()).ifPresent(res -> {
                    inventoryService.confirmReservation(res.getReservationKey());
                });
            }
        }
    }

    private void releaseOrderInventory(Order order) {
        for (OrderItem item : order.getItems()) {
            if (item.getReservationId() != null) {
                reservationRepository.findById(item.getReservationId()).ifPresent(res -> {
                    inventoryService.releaseReservation(res.getReservationKey());
                });
            }
        }
    }

    public OrderResponse toOrderResponse(Order order) {
        List<OrderItemResponse> items = order.getItems().stream()
            .map(i -> OrderItemResponse.builder()
                .id(i.getId())
                .variantId(i.getVariantId())
                .sellerId(i.getSellerId())
                .sellerListingId(i.getSellerListingId())
                .productTitle(extractTitleFromSnapshot(i.getProductSnapshot()))
                .sku(extractSkuFromSnapshot(i.getProductSnapshot()))
                .qty(i.getQty())
                .unitPricePaisa(i.getUnitPricePaisa())
                .mrpPaisa(i.getMrpPaisa())
                .discountPaisa(i.getDiscountPaisa())
                .taxPaisa(i.getTaxPaisa())
                .totalPaisa(i.getTotalPaisa())
                .status(i.getStatus())
                .build())
            .collect(Collectors.toList());

        return OrderResponse.builder()
            .id(order.getId())
            .orderNumber(order.getOrderNumber())
            .customerId(order.getCustomerId())
            .status(order.getStatus())
            .shippingAddressSnapshot(order.getShippingAddressSnapshot())
            .subtotalPaisa(order.getSubtotalPaisa())
            .discountPaisa(order.getDiscountPaisa())
            .taxPaisa(order.getTaxPaisa())
            .shippingPaisa(order.getShippingPaisa())
            .totalPaisa(order.getTotalPaisa())
            .couponCode(order.getCouponCode())
            .notes(order.getNotes())
            .items(items)
            .createdAt(order.getCreatedAt())
            .build();
    }

    private String generateOrderNumber() {
        String dateStr = LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE);
        int rand = ThreadLocalRandom.current().nextInt(10000, 99999);
        return "ORD-" + dateStr + "-" + rand;
    }

    private String extractTitleFromSnapshot(String snapshot) {
        try {
            var node = objectMapper.readTree(snapshot);
            return node.path("title").asText("Product");
        } catch (Exception e) {
            return "Product";
        }
    }

    private String extractSkuFromSnapshot(String snapshot) {
        try {
            var node = objectMapper.readTree(snapshot);
            return node.path("sku").asText("SKU");
        } catch (Exception e) {
            return "SKU";
        }
    }

    @Transactional(readOnly = true)
    public PageResponse<SellerOrderResponse> getSellerOrders(
            UUID sellerId, OrderItemStatus status, String search, Instant from, Instant to, Pageable pageable) {

        String q = search == null || search.isBlank() ? null : search.trim();
        Page<OrderItem> page = orderItemRepository.searchSellerItems(sellerId, status, q, from, to, pageable);
        List<SellerOrderResponse> list = page.getContent().stream()
            .map(this::toSellerOrderResponse)
            .collect(Collectors.toList());

        return new PageResponse<>(list, page.getTotalElements(), null, page.hasNext());
    }

    @Transactional(readOnly = true)
    public SellerOrderResponse getSellerOrderDetail(UUID sellerId, UUID orderItemId) {
        OrderItem item = orderItemRepository.findById(orderItemId)
            .orElseThrow(() -> new ResourceNotFoundException("OrderItem", orderItemId.toString()));
        if (!item.getSellerId().equals(sellerId)) {
            throw new ResourceNotFoundException("Order item", orderItemId.toString());
        }
        return toSellerOrderResponse(item);
    }

    @Transactional
    public SellerOrderResponse packOrderItem(UUID sellerId, UUID orderItemId) {
        OrderItem item = sellerItem(sellerId, orderItemId);
        fulfilmentService.transitionItemAs(sellerActor(), orderItemId, com.ecommerce.marketplace.fulfilment.service.FulfilmentService.TransitionRequest.to(com.ecommerce.marketplace.fulfilment.model.FulfilmentStatus.PACKED, null));
        return toSellerOrderResponse(orderItemRepository.findById(item.getId()).orElseThrow());
    }

    @Transactional
    public SellerOrderResponse shipOrderItem(UUID sellerId, UUID orderItemId, ShipOrderRequest request) {
        OrderItem item = sellerItem(sellerId, orderItemId);
        fulfilmentService.transitionItemAs(sellerActor(), orderItemId, new com.ecommerce.marketplace.fulfilment.service.FulfilmentService.TransitionRequest(
            com.ecommerce.marketplace.fulfilment.model.FulfilmentStatus.SHIPPED, null, request.getCarrierName(), request.getTrackingNumber(),
            request.getTrackingUrl() == null || request.getTrackingUrl().isBlank() ? null : request.getTrackingUrl().trim(), null, null));
        return toSellerOrderResponse(orderItemRepository.findById(item.getId()).orElseThrow());
    }

    @Transactional
    public SellerOrderResponse cancelOrderItem(UUID sellerId, UUID orderItemId, String reason) {
        OrderItem item = orderItemRepository.findById(orderItemId)
            .orElseThrow(() -> new ResourceNotFoundException("OrderItem", orderItemId.toString()));
        if (!item.getSellerId().equals(sellerId)) {
            throw new ResourceNotFoundException("Order item", orderItemId.toString());
        }
        if (inFulfilment(item)) {
            throw new BusinessRuleException("The warehouse has already started picking this item", "ALREADY_IN_FULFILMENT");
        }
        fulfilmentService.transitionItemAs(sellerActor(), orderItemId, com.ecommerce.marketplace.fulfilment.service.FulfilmentService.TransitionRequest.to(com.ecommerce.marketplace.fulfilment.model.FulfilmentStatus.CANCELLED, reason));
        return toSellerOrderResponse(orderItemRepository.findById(item.getId()).orElseThrow());
    }

    /** The seller's own item, warehouse-fulfilled items excluded (404 / 409 FULFILLED_BY_WAREHOUSE). */
    private OrderItem sellerItem(UUID sellerId, UUID orderItemId) {
        OrderItem item = orderItemRepository.findById(orderItemId)
            .orElseThrow(() -> new ResourceNotFoundException("OrderItem", orderItemId.toString()));
        if (!item.getSellerId().equals(sellerId)) {
            throw new ResourceNotFoundException("Order item", orderItemId.toString());
        }
        if (item.getFulfillmentWarehouseId() != null) {
            throw new BusinessRuleException("This item is fulfilled by the marketplace warehouse", "FULFILLED_BY_WAREHOUSE");
        }
        return item;
    }

    private static com.ecommerce.marketplace.fulfilment.service.FulfilmentService.Actor sellerActor() {
        return new com.ecommerce.marketplace.fulfilment.service.FulfilmentService.Actor(com.ecommerce.marketplace.fulfilment.service.FulfilmentService.currentUserId(), com.ecommerce.marketplace.fulfilment.model.ActorRole.SELLER);
    }


    /** Warehouse-fulfilled item already on a live pick list. */
    private boolean inFulfilment(OrderItem item) {
        return item.getFulfillmentWarehouseId() != null && item.getId() != null
            && picklistItemRepository.existsByOrderItemIdAndPicklist_StatusNot(item.getId(), com.ecommerce.marketplace.warehouse.model.PicklistStatus.CANCELLED);
    }

    private List<String> allowedActions(OrderItem item, boolean inFulfilment) {
        List<String> actions = new java.util.ArrayList<>();
        Order order = item.getOrder();
        boolean paid = order != null && (order.getStatus() == OrderStatus.PAID || order.getStatus() == OrderStatus.PROCESSING);
        boolean byWarehouse = item.getFulfillmentWarehouseId() != null;
        // same rule book as the transition endpoints
        var next = transitionPolicy.allowed(com.ecommerce.marketplace.fulfilment.model.ActorRole.SELLER, fulfilmentService.typeOf(item), fulfilmentService.statusOf(item))
            .stream().map(com.ecommerce.marketplace.fulfilment.service.StatusTransitionPolicy.Allowed::to).toList();
        if (!byWarehouse && paid && next.contains(com.ecommerce.marketplace.fulfilment.model.FulfilmentStatus.PACKED)) actions.add("PACK");
        if (!byWarehouse && next.contains(com.ecommerce.marketplace.fulfilment.model.FulfilmentStatus.SHIPPED)) actions.add("SHIP");
        if (!inFulfilment && next.contains(com.ecommerce.marketplace.fulfilment.model.FulfilmentStatus.CANCELLED)) actions.add("CANCEL");
        return actions;
    }

    public SellerOrderResponse toSellerOrderResponse(OrderItem item) {
        boolean fulfilling = inFulfilment(item);
        Order order = item.getOrder();
        String customerName = "Customer";
        String customerPhone = "";
        String fullAddress = "";
        String city = "";
        String state = "";
        String pincode = "";

        if (order != null && order.getShippingAddressSnapshot() != null) {
            try {
                var node = objectMapper.readTree(order.getShippingAddressSnapshot());
                customerName = node.path("recipientName").asText(node.path("name").asText("Customer"));
                customerPhone = node.path("phone").asText("");
                String addr1 = node.path("addressLine1").asText(node.path("street").asText(""));
                String addr2 = node.path("addressLine2").asText("");
                city = node.path("city").asText("");
                state = node.path("state").asText("");
                pincode = node.path("pincode").asText(node.path("postalCode").asText(""));
                fullAddress = (addr1 + " " + addr2).trim();
            } catch (Exception ignored) {}
        }

        String productTitle = extractTitleFromSnapshot(item.getProductSnapshot());
        String sku = extractSkuFromSnapshot(item.getProductSnapshot());
        String imageUrl = null;
        try {
            var node = objectMapper.readTree(item.getProductSnapshot());
            imageUrl = node.path("imageUrl").asText(node.path("primaryImageUrl").asText(null));
        } catch (Exception ignored) {}

        return SellerOrderResponse.builder()
            .orderId(order != null ? order.getId() : null)
            .orderItemId(item.getId())
            .orderNumber(order != null ? order.getOrderNumber() : "N/A")
            .customerId(order != null ? order.getCustomerId() : null)
            .customerName(customerName)
            .customerPhone(customerPhone)
            .shippingAddress(fullAddress)
            .city(city)
            .state(state)
            .pincode(pincode)
            .variantId(item.getVariantId())
            .productTitle(productTitle)
            .sku(sku)
            .imageUrl(imageUrl)
            .qty(item.getQty())
            .unitPricePaisa(item.getUnitPricePaisa())
            .totalPaisa(item.getTotalPaisa())
            .taxPaisa(item.getTaxPaisa())
            .status(item.getStatus())
            .carrierName(item.getCarrierName())
            .trackingNumber(item.getTrackingNumber())
            .trackingUrl(item.getTrackingUrl())
            .packedAt(item.getPackedAt())
            .shippedAt(item.getShippedAt())
            .cancelledAt(item.getCancelledAt())
            .cancelReason(item.getCancelReason())
            .allowedActions(allowedActions(item, fulfilling))
            .inWarehouseFulfilment(fulfilling)
            .fulfilledByWarehouse(item.getFulfillmentWarehouseId() != null)
            .orderStatus(order != null ? order.getStatus().name() : "UNKNOWN")
            .createdAt(item.getCreatedAt() != null ? item.getCreatedAt() : (order != null ? order.getCreatedAt() : null))
            .build();
    }
}

