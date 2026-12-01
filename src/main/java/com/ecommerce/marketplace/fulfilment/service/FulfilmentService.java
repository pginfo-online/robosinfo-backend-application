package com.ecommerce.marketplace.fulfilment.service;

import com.ecommerce.marketplace.common.exception.BusinessRuleException;
import com.ecommerce.marketplace.common.exception.RequestValidationException;
import com.ecommerce.marketplace.common.exception.ResourceNotFoundException;
import com.ecommerce.marketplace.common.exception.UnauthorizedException;
import com.ecommerce.marketplace.delivery.model.Shipment;
import com.ecommerce.marketplace.common.exception.ForbiddenException;
import com.ecommerce.marketplace.delivery.model.ShipmentItem;
import com.ecommerce.marketplace.delivery.model.ShipmentStatus;
import com.ecommerce.marketplace.delivery.repository.ShipmentItemRepository;
import com.ecommerce.marketplace.delivery.repository.ShipmentRepository;
import com.ecommerce.marketplace.fulfilment.model.*;
import com.ecommerce.marketplace.fulfilment.model.StatusHistory.EntityType;
import com.ecommerce.marketplace.fulfilment.repository.StatusHistoryRepository;
import com.ecommerce.marketplace.fulfilment.service.StatusTransitionPolicy.Requirement;
import com.ecommerce.marketplace.identity.repository.UserRepository;
import com.ecommerce.marketplace.identity.security.UserPrincipal;
import com.ecommerce.marketplace.inventory.repository.InventoryReservationRepository;
import com.ecommerce.marketplace.inventory.service.InventoryService;
import com.ecommerce.marketplace.notification.model.NotificationType;
import com.ecommerce.marketplace.notification.service.NotificationHub;
import com.ecommerce.marketplace.order.model.Order;
import com.ecommerce.marketplace.order.model.OrderItem;
import com.ecommerce.marketplace.order.model.OrderItemStatus;
import com.ecommerce.marketplace.order.model.OrderStatus;
import com.ecommerce.marketplace.order.repository.OrderItemRepository;
import com.ecommerce.marketplace.order.repository.OrderRepository;
import com.ecommerce.marketplace.payment.service.OrderRefundService;
import com.ecommerce.marketplace.seller.repository.SellerRepository;
import com.ecommerce.marketplace.seller.security.CurrentSellerService;
import com.ecommerce.marketplace.warehouse.repository.PackingSlipRepository;
import com.ecommerce.marketplace.wms.security.CurrentStaffService;
import com.ecommerce.marketplace.wms.service.WmsInboundOps;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Collectors;

import static com.ecommerce.marketplace.fulfilment.model.FulfilmentStatus.*;

/**
 * Applies every order-item / shipment status change: resolves the actor from the security context + ownership, asks
 * {@link StatusTransitionPolicy}, moves the entities through their existing state machines, keeps order, items and
 * shipments in sync in one transaction (@Version guards concurrent edits), writes status_history and notifies.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class FulfilmentService {

    private final StatusTransitionPolicy policy;
    private final OrderRepository orderRepository;
    private final OrderItemRepository orderItemRepository;
    private final ShipmentRepository shipmentRepository;
    private final ShipmentItemRepository shipmentItemRepository;
    private final PackingSlipRepository packingSlipRepository;
    private final StatusHistoryRepository historyRepository;
    private final InventoryReservationRepository reservationRepository;
    private final InventoryService inventoryService;
    private final OrderRefundService refundService;
    private final NotificationHub notificationHub;
    private final SellerRepository sellerRepository;
    private final UserRepository userRepository;
    private final CurrentSellerService currentSellerService;
    private final CurrentStaffService currentStaffService;
    private final JdbcTemplate jdbc;

    public record Actor(UUID id, ActorRole role) {
        public static final Actor SYSTEM = new Actor(null, ActorRole.SYSTEM);
    }

    public record TransitionRequest(
        @NotNull(message = "Choose the new status") FulfilmentStatus to,
        @Size(max = 500, message = "Reason must be at most 500 characters") String reason,
        @Size(max = 100, message = "Courier must be at most 100 characters") String carrierName,
        @Size(max = 100, message = "Tracking number must be at most 100 characters")
        @Pattern(regexp = "^[A-Za-z0-9][A-Za-z0-9 ./_-]*$", message = "Tracking number: letters, numbers, space . / _ - only") String trackingNumber,
        @Size(max = 500) @Pattern(regexp = "^https?://\\S+$", message = "Tracking link must start with http:// or https://") String trackingUrl,
        @Size(max = 10) String otp,
        Long version) {

        public static TransitionRequest to(FulfilmentStatus to, String reason) {
            return new TransitionRequest(to, reason, null, null, null, null, null);
        }
    }

    public record TransitionsView(String subject, UUID id, UUID orderId, FulfilmentStatus status, FulfilmentType fulfilmentType,
                                  ActorRole actorRole, Long version, List<StatusTransitionPolicy.Allowed> transitions,
                                  boolean canShipYourself) {}

    public record HistoryEntry(UUID id, String entityType, UUID entityId, String fromStatus, String toStatus, String actorRole,
                               String actorName, String reason, String carrierName, String trackingNumber, String trackingUrl, Instant at) {}

    // ── Status derivation ───────────────────────────────────────────────
    public FulfilmentType typeOf(OrderItem item) {
        return item.getFulfillmentWarehouseId() != null ? FulfilmentType.WAREHOUSE : FulfilmentType.SELLER;
    }

    public FulfilmentType typeOf(Shipment s) {
        return s.getWarehouseId() != null ? FulfilmentType.WAREHOUSE : FulfilmentType.SELLER;
    }

    public Optional<Shipment> shipmentOf(OrderItem item) {
        return shipmentItemRepository.findByOrderItemId(item.getId()).stream().map(ShipmentItem::getShipment)
            .filter(s -> s.getStatus() != ShipmentStatus.CANCELLED).findFirst();
    }

    public FulfilmentStatus statusOf(OrderItem item) {
        return switch (item.getStatus()) {
            case CANCELLED -> CANCELLED;
            case RETURNED -> RETURNED;
            case DELIVERED -> DELIVERED;
            case SHIPPED -> shipmentOf(item).map(FulfilmentService::afterDispatch).orElse(SHIPPED);
            case PROCESSING -> PACKED;
            case CREATED, CONFIRMED -> typeOf(item) == FulfilmentType.WAREHOUSE && picked(item.getId(), item.getQty()) ? PICKED : PLACED;
        };
    }

    public FulfilmentStatus statusOf(Shipment s) {
        if (s.getStatus() == ShipmentStatus.CANCELLED) return CANCELLED;
        if (s.getStatus() != ShipmentStatus.CREATED && s.getStatus() != ShipmentStatus.ASSIGNED) return afterDispatch(s);
        List<OrderItem> live = liveItems(s);
        if (live.isEmpty()) return CANCELLED;
        if (packingSlipRepository.findByShipmentId(s.getId()).isPresent()
            || live.stream().allMatch(i -> i.getStatus() == OrderItemStatus.PROCESSING)) return PACKED;
        if (live.stream().allMatch(i -> picked(i.getId(), i.getQty()))) return PICKED;
        return PLACED;
    }

    private static FulfilmentStatus afterDispatch(Shipment s) {
        return switch (s.getStatus()) {
            case IN_TRANSIT -> IN_TRANSIT;
            case OUT_FOR_DELIVERY -> OUT_FOR_DELIVERY;
            case FAILED -> FAILED;
            case RETURNED -> RETURNED;
            case DELIVERED -> DELIVERED;
            case CANCELLED -> CANCELLED;
            default -> SHIPPED;
        };
    }

    private boolean picked(UUID orderItemId, int qty) {
        Integer n = jdbc.queryForObject("""
            SELECT COALESCE(SUM(pi.qty_picked), 0) FROM warehouse_schema.picklist_items pi
            JOIN warehouse_schema.picklists p ON p.id = pi.picklist_id
            WHERE pi.order_item_id = ? AND p.status <> 'CANCELLED'
            """, Integer.class, orderItemId);
        return n != null && n >= qty && qty > 0;
    }

    private List<OrderItem> liveItems(Shipment s) {
        return orderItemRepository.findAllById(s.getItems().stream().map(ShipmentItem::getOrderItemId).toList()).stream()
            .filter(i -> i.getStatus() != OrderItemStatus.CANCELLED).toList();
    }

    // ── Actor resolution (security context + ownership; 404 when unrelated) ─────
    public Actor actorForItem(UserPrincipal p, OrderItem item) {
        requireAuth(p);
        if (CurrentSellerService.isAdmin(p)) return new Actor(p.getId(), ActorRole.ADMIN);
        if (item.getFulfillmentWarehouseId() != null && item.getFulfillmentWarehouseId().equals(staffWarehouse(p))) {
            return new Actor(p.getId(), ActorRole.WAREHOUSE_STAFF);
        }
        UUID sellerId = sellerId(p);
        if (sellerId != null && sellerId.equals(item.getSellerId())) return new Actor(p.getId(), ActorRole.SELLER);
        if (item.getOrder() != null && p.getId().equals(item.getOrder().getCustomerId())) return new Actor(p.getId(), ActorRole.CUSTOMER);
        throw new ResourceNotFoundException("Order item", String.valueOf(item.getId()));
    }

    public Actor actorForShipment(UserPrincipal p, Shipment s) {
        requireAuth(p);
        if (CurrentSellerService.isAdmin(p)) return new Actor(p.getId(), ActorRole.ADMIN);
        if (s.getWarehouseId() != null && s.getWarehouseId().equals(staffWarehouse(p))) return new Actor(p.getId(), ActorRole.WAREHOUSE_STAFF);
        if (CurrentSellerService.hasAuthority(p, "ROLE_DELIVERY_PARTNER") && p.getId().equals(s.getDeliveryPartnerId())) {
            return new Actor(p.getId(), ActorRole.DELIVERY_PARTNER);
        }
        UUID sellerId = sellerId(p);
        if (sellerId != null && sellerId.equals(s.getSellerId())) return new Actor(p.getId(), ActorRole.SELLER);
        Order order = orderRepository.findById(s.getOrderId()).orElse(null);
        if (order != null && p.getId().equals(order.getCustomerId())) return new Actor(p.getId(), ActorRole.CUSTOMER);
        throw new ResourceNotFoundException("Shipment", String.valueOf(s.getId()));
    }

    /** The signed-in user's id from the security context (null for system work such as payment webhooks). */
    public static UUID currentUserId() {
        var auth = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getPrincipal() instanceof UserPrincipal up ? up.getId() : null;
    }

    private static void requireAuth(UserPrincipal p) {
        if (p == null) throw new UnauthorizedException("UNAUTHORIZED", "Authentication required");
    }

    private UUID staffWarehouse(UserPrincipal p) {
        if (!CurrentStaffService.isStaff(p)) return null;
        return currentStaffService.findAssignment(p.getId()).filter(CurrentStaffService.Assignment::active)
            .map(CurrentStaffService.Assignment::warehouseId).orElse(null);
    }

    private UUID sellerId(UserPrincipal p) {
        return CurrentSellerService.isSeller(p) ? currentSellerService.find(p).map(s -> s.getId()).orElse(null) : null;
    }

    // ── Allowed transitions ─────────────────────────────────────────────
    @Transactional(readOnly = true)
    public TransitionsView itemTransitions(UserPrincipal p, UUID itemId) {
        OrderItem item = item(itemId);
        return view(actorForItem(p, item), item);
    }

    @Transactional(readOnly = true)
    public TransitionsView shipmentTransitions(UserPrincipal p, UUID shipmentId) {
        Shipment s = shipment(shipmentId);
        return view(actorForShipment(p, s), s);
    }

    private TransitionsView view(Actor a, OrderItem item) {
        FulfilmentStatus st = statusOf(item);
        List<StatusTransitionPolicy.Allowed> allowed = new ArrayList<>(policy.allowed(a.role(), typeOf(item), st));
        // a warehouse item can't be withdrawn by its seller once it is on a pick list
        if (a.role() == ActorRole.SELLER && typeOf(item) == FulfilmentType.WAREHOUSE && !st.isShippedOrLater() && inFulfilment(item)) allowed.clear();
        if (a.role() == ActorRole.SELLER || a.role() == ActorRole.ADMIN) allowed.removeIf(t -> !paidFor(item) && t.to() != CANCELLED);
        return new TransitionsView("ORDER_ITEM", item.getId(), item.getOrder().getId(), st, typeOf(item), a.role(), item.getVersion(), allowed,
            a.role() == ActorRole.SELLER && canShipYourself(item, st));
    }

    private TransitionsView view(Actor a, Shipment s) {
        FulfilmentStatus st = statusOf(s);
        return new TransitionsView("SHIPMENT", s.getId(), s.getOrderId(), st, typeOf(s), a.role(), s.getVersion(),
            policy.allowed(a.role(), typeOf(s), st), false);
    }

    // ── Transitions (HTTP entry points) ─────────────────────────────────
    @Transactional
    public TransitionsView transitionItem(UserPrincipal p, UUID itemId, TransitionRequest req) {
        OrderItem item = item(itemId);
        Actor a = actorForItem(p, item);
        checkVersion(req.version(), item.getVersion());
        applyToItem(a, item, req, false);
        return view(a, item(itemId));
    }

    @Transactional(noRollbackFor = OtpMismatchException.class)
    public TransitionsView transitionShipment(UserPrincipal p, UUID shipmentId, TransitionRequest req) {
        Shipment s = shipment(shipmentId);
        Actor a = actorForShipment(p, s);
        checkVersion(req.version(), s.getVersion());
        applyToShipment(a, s, req, false);
        return view(a, shipment(shipmentId));
    }

    /** Same as {@link #transitionShipment} for callers that already resolved the actor (delivery partner, WMS scans). */
    @Transactional(noRollbackFor = OtpMismatchException.class)
    public void transitionShipmentAs(Actor a, UUID shipmentId, TransitionRequest req, boolean fromScanner) {
        applyToShipment(a, shipment(shipmentId), req, fromScanner);
    }

    private boolean canShipYourself(OrderItem item, FulfilmentStatus st) {
        return typeOf(item) == FulfilmentType.WAREHOUSE && st == PLACED && paidFor(item) && !inFulfilment(item);
    }

    /**
     * The seller ships a warehouse-fulfilled item from their own stock instead. Only while the warehouse hasn't started on
     * it (paid, not on a pick list): the unit the order took from the warehouse goes back to sellable warehouse stock, the
     * item leaves the warehouse shipment, and from now on it follows the seller flow (pack, ship, courier steps).
     */
    @Transactional
    public TransitionsView shipYourself(UserPrincipal p, UUID itemId, Long version) {
        OrderItem item = item(itemId);
        Actor a = actorForItem(p, item);
        if (a.role() != ActorRole.SELLER) {
            throw new ForbiddenException("Only the item's seller can take over shipping", "SELLER_ONLY");
        }
        checkVersion(version, item.getVersion());
        if (typeOf(item) != FulfilmentType.WAREHOUSE) {
            throw new BusinessRuleException("You already ship this item yourself", "ALREADY_SELF_FULFILLED");
        }
        if (!canShipYourself(item, statusOf(item))) {
            throw new BusinessRuleException("The warehouse has already started on this item (or it isn't paid yet)", "ALREADY_IN_FULFILMENT");
        }
        Order order = item.getOrder();
        UUID warehouseId = item.getFulfillmentWarehouseId();
        // the warehouse still holds the unit: put it back into sellable stock there
        if (item.getReservationId() != null) {
            reservationRepository.findById(item.getReservationId())
                .ifPresent(r -> inventoryService.returnCancelledStock(r.getReservationKey(), order.getId()));
        }
        // leave the warehouse shipment (cancel it when nothing else is on it)
        for (ShipmentItem si : shipmentItemRepository.findByOrderItemId(item.getId())) {
            Shipment s = si.getShipment();
            if (s.getStatus() == ShipmentStatus.CANCELLED || s.getWarehouseId() == null) continue;
            s.getItems().remove(si);
            if (s.getItems().isEmpty() && s.getStatus().canTransitionTo(ShipmentStatus.CANCELLED)) s.setStatus(ShipmentStatus.CANCELLED);
            shipmentRepository.saveAndFlush(s);
        }
        item.setFulfillmentWarehouseId(null);
        orderItemRepository.saveAndFlush(item);
        record(EntityType.ORDER_ITEM, item.getId(), order.getId(), PLACED, PLACED, a, "Seller ships this item from their own stock", null);
        notificationHub.notifyWarehouseStaff(warehouseId, "Removed from Outbound: " + order.getOrderNumber(),
            "The seller is shipping this item themselves. Its unit is back in sellable stock.");
        return view(a, item(itemId));
    }

    /** Seller-panel shortcuts (pack / ship / cancel) go through the same policy. */
    @Transactional
    public void transitionItemAs(Actor a, UUID itemId, TransitionRequest req) {
        applyToItem(a, item(itemId), req, false);
    }

    private void applyToItem(Actor a, OrderItem item, TransitionRequest req, boolean fromScanner) {
        FulfilmentStatus from = statusOf(item);
        // after dispatch the shipment carries the status (created on the fly for items shipped before shipments existed)
        if (from == SHIPPED || from == IN_TRANSIT || from == OUT_FOR_DELIVERY || from == FAILED) {
            Shipment s = shipmentOf(item).orElseGet(() -> sellerShipment(item, item.getCarrierName(), item.getTrackingUrl()));
            applyToShipment(a, s, req, fromScanner);
            return;
        }
        FulfilmentType type = typeOf(item);
        Set<Requirement> requires = policy.check(a.role(), type, from, req.to());
        validate(requires, req, fromScanner, a);
        Order order = item.getOrder();
        switch (req.to()) {
            case PACKED -> {
                if (type == FulfilmentType.WAREHOUSE) throw useScanner();
                requirePaid(order);
                moveItem(item, OrderItemStatus.PROCESSING);
                item.setPackedAt(Instant.now());
                orderItemRepository.saveAndFlush(item);
                record(EntityType.ORDER_ITEM, item.getId(), order.getId(), from, PACKED, a, req.reason(), null);
            }
            case SHIPPED -> {
                if (type == FulfilmentType.WAREHOUSE) {
                    Shipment s = shipmentOf(item).orElseThrow(() -> new BusinessRuleException("No warehouse shipment for this item", "SHIPMENT_NOT_FOUND"));
                    applyToShipment(a, s, req, fromScanner);
                    return;
                }
                requirePaid(order);
                String carrier = trimToNull(req.carrierName());
                moveItem(item, OrderItemStatus.SHIPPED);
                item.setCarrierName(carrier);
                item.setTrackingNumber(trimToNull(req.trackingNumber()));
                item.setTrackingUrl(trimToNull(req.trackingUrl()));
                item.setShippedAt(Instant.now());
                orderItemRepository.saveAndFlush(item);
                Shipment s = sellerShipment(item, carrier, item.getTrackingUrl());
                record(EntityType.ORDER_ITEM, item.getId(), order.getId(), from, SHIPPED, a, req.reason(), item);
                record(EntityType.SHIPMENT, s.getId(), order.getId(), from, SHIPPED, a, req.reason(), item);
                notifyCustomer(order, NotificationType.ORDER_SHIPPED, "Your order " + order.getOrderNumber() + " has shipped",
                    trackingLine(item.getCarrierName(), item.getTrackingNumber()));
            }
            case CANCELLED -> cancelItem(a, item, from, req.reason());
            default -> throw new BusinessRuleException("This step is recorded on the shipment", "USE_SHIPMENT");
        }
        syncOrder(order, a, req.reason());
    }

    private void applyToShipment(Actor a, Shipment s, TransitionRequest req, boolean fromScanner) {
        FulfilmentStatus from = statusOf(s);
        FulfilmentType type = typeOf(s);
        Set<Requirement> requires = policy.check(a.role(), type, from, req.to());
        validate(requires, req, fromScanner, a);
        Order order = orderRepository.findById(s.getOrderId()).orElseThrow(() -> new ResourceNotFoundException("Order", s.getOrderId().toString()));
        List<OrderItem> live = liveItems(s);
        switch (req.to()) {
            case PICKED -> {
                if (!fromScanner) throw useScanner();
                record(EntityType.SHIPMENT, s.getId(), order.getId(), from, PICKED, a, null, null);
            }
            case PACKED -> {
                if (!fromScanner && type == FulfilmentType.WAREHOUSE) throw useScanner();
                requirePaid(order);
                for (OrderItem i : live) {
                    moveItem(i, OrderItemStatus.PROCESSING);
                    i.setPackedAt(Instant.now());
                    orderItemRepository.saveAndFlush(i);
                }
                record(EntityType.SHIPMENT, s.getId(), order.getId(), from, PACKED, a, req.reason(), null);
            }
            case SHIPPED -> {
                requirePaid(order);
                if (type == FulfilmentType.WAREHOUSE && a.role() != ActorRole.ADMIN && packingSlipRepository.findByShipmentId(s.getId()).isEmpty()) {
                    throw new BusinessRuleException("Pack the shipment first", "NOT_PACKED");
                }
                moveShipment(s, ShipmentStatus.PICKED_UP);
                String carrier = trimToNull(req.carrierName());
                if (carrier != null) s.setCarrierName(carrier);
                if (trimToNull(req.trackingUrl()) != null) s.setTrackingUrl(req.trackingUrl().trim());
                shipmentRepository.saveAndFlush(s);
                String tracking = trimToNull(req.trackingNumber()) != null ? req.trackingNumber().trim() : s.getAwbNumber();
                Instant now = Instant.now();
                OrderItem sample = null;
                for (OrderItem i : live) {
                    if (i.getStatus() != OrderItemStatus.PROCESSING) moveItem(i, OrderItemStatus.PROCESSING);
                    moveItem(i, OrderItemStatus.SHIPPED);
                    i.setCarrierName(carrier != null ? carrier : s.getCarrierName());
                    i.setTrackingNumber(tracking);
                    i.setTrackingUrl(s.getTrackingUrl());
                    i.setShippedAt(now);
                    orderItemRepository.saveAndFlush(i);
                    record(EntityType.ORDER_ITEM, i.getId(), order.getId(), from, SHIPPED, a, req.reason(), i);
                    sample = i;
                }
                record(EntityType.SHIPMENT, s.getId(), order.getId(), from, SHIPPED, a, req.reason(), sample);
                notifyCustomer(order, NotificationType.ORDER_SHIPPED, "Your order " + order.getOrderNumber() + " has shipped",
                    trackingLine(sample == null ? s.getCarrierName() : sample.getCarrierName(), tracking));
                notifySellerOf(s, a, "Order " + order.getOrderNumber() + " dispatched from the warehouse", trackingLine(s.getCarrierName(), tracking));
            }
            case IN_TRANSIT -> {
                moveShipment(s, ShipmentStatus.IN_TRANSIT);
                shipmentRepository.saveAndFlush(s);
                record(EntityType.SHIPMENT, s.getId(), order.getId(), from, IN_TRANSIT, a, req.reason(), null);
                notifyCustomer(order, NotificationType.ORDER_SHIPPED, "Order " + order.getOrderNumber() + " is in transit", "It's on its way to your city.");
            }
            case OUT_FOR_DELIVERY -> {
                moveShipment(s, ShipmentStatus.OUT_FOR_DELIVERY);
                String otp = String.format("%04d", ThreadLocalRandom.current().nextInt(1000, 10000));
                s.setDeliveryOtp(otp);
                s.setOtpAttempts(0);
                shipmentRepository.saveAndFlush(s);
                record(EntityType.SHIPMENT, s.getId(), order.getId(), from, OUT_FOR_DELIVERY, a, req.reason(), null);
                if (s.getDeliveryPartnerId() != null) {
                    safely(() -> notificationHub.dispatchOutForDelivery(order.getCustomerId(), null, s.getAwbNumber(), otp));
                } else {
                    notifyCustomer(order, NotificationType.OUT_FOR_DELIVERY, "Order " + order.getOrderNumber() + " is out for delivery", "It arrives today.");
                }
            }
            case DELIVERED -> {
                if (a.role() == ActorRole.DELIVERY_PARTNER) checkOtp(s, req.otp());
                moveShipment(s, ShipmentStatus.DELIVERED);
                s.setDeliveredAt(Instant.now());
                shipmentRepository.saveAndFlush(s);
                for (OrderItem i : live) {
                    moveItem(i, OrderItemStatus.DELIVERED);
                    orderItemRepository.saveAndFlush(i);
                    record(EntityType.ORDER_ITEM, i.getId(), order.getId(), from, DELIVERED, a, req.reason(), null);
                }
                record(EntityType.SHIPMENT, s.getId(), order.getId(), from, DELIVERED, a, req.reason(), null);
                notifyCustomer(order, NotificationType.ORDER_DELIVERED, "Order " + order.getOrderNumber() + " was delivered",
                    "Enjoy! You can review it or request a return from your orders page.");
                notifySellerOf(s, a, "Order " + order.getOrderNumber() + " was delivered", "Delivered to the customer.");
            }
            case FAILED -> {
                moveShipment(s, ShipmentStatus.FAILED);
                s.setFailedReason(req.reason().trim());
                shipmentRepository.saveAndFlush(s);
                record(EntityType.SHIPMENT, s.getId(), order.getId(), from, FAILED, a, req.reason(), null);
                notifyCustomer(order, NotificationType.ORDER_UPDATE, "Delivery attempt for " + order.getOrderNumber() + " didn't succeed",
                    "We'll try again soon.");
                notifySellerOf(s, a, "Delivery failed for order " + order.getOrderNumber(), req.reason().trim());
            }
            case RETURNED -> {
                moveShipment(s, ShipmentStatus.RETURNED);
                shipmentRepository.saveAndFlush(s);
                for (OrderItem i : live) {
                    moveItem(i, OrderItemStatus.RETURNED);
                    orderItemRepository.saveAndFlush(i);
                    record(EntityType.ORDER_ITEM, i.getId(), order.getId(), from, RETURNED, a, req.reason(), null);
                }
                record(EntityType.SHIPMENT, s.getId(), order.getId(), from, RETURNED, a, req.reason(), null);
                notifyCustomer(order, NotificationType.ORDER_UPDATE, "Order " + order.getOrderNumber() + " is being returned to the seller",
                    "It couldn't be delivered. Contact support for a refund.");
                notifySellerOf(s, a, "Order " + order.getOrderNumber() + " is returning to origin", req.reason());
            }
            case CANCELLED -> {
                for (OrderItem i : live) cancelItem(a, i, statusOf(i), req.reason());
            }
            default -> throw new BusinessRuleException("Unsupported step", "INVALID_TRANSITION");
        }
        syncOrder(order, a, req.reason());
    }

    // ── Customer / admin order-level actions ────────────────────────────
    /** Customer cancels the whole order: allowed until anything has shipped; a paid order is refunded in full. */
    @Transactional
    public Order customerCancel(UUID customerId, UUID orderId, String reason) {
        Order order = orderRepository.findById(orderId).filter(o -> o.getCustomerId().equals(customerId))
            .orElseThrow(() -> new ResourceNotFoundException("Order", orderId.toString()));
        Actor a = new Actor(customerId, ActorRole.CUSTOMER);
        List<OrderItem> live = order.getItems().stream().filter(i -> i.getStatus() != OrderItemStatus.CANCELLED).toList();
        if (live.isEmpty()) throw new BusinessRuleException("This order is already cancelled", "STATUS_FINAL");
        for (OrderItem i : live) {
            if (statusOf(i).isShippedOrLater()) {
                throw new BusinessRuleException("Part of this order has already shipped, so it can't be cancelled. "
                    + "You can request a return after delivery.", "ALREADY_SHIPPED");
            }
        }
        for (OrderItem i : live) {
            FulfilmentStatus from = statusOf(i);
            policy.check(ActorRole.CUSTOMER, typeOf(i), from, CANCELLED);
            cancelItem(a, i, from, reason);
        }
        syncOrder(order, a, reason);
        return order;
    }

    /**
     * Admin override of the whole order (reason required): CANCELLED, PROCESSING, SHIPPED and DELIVERED cascade to the
     * items and shipments through their state machines; everything is written to the history with the reason.
     */
    @Transactional
    public Order adminOverrideOrder(UUID adminId, UUID orderId, OrderStatus next, String reason) {
        String why = requireReason(reason);
        Order order = orderRepository.findById(orderId).orElseThrow(() -> new ResourceNotFoundException("Order", orderId.toString()));
        if (!order.getStatus().canTransitionTo(next)) {
            throw new BusinessRuleException("Invalid state transition from " + order.getStatus() + " to " + next, "INVALID_STATE_TRANSITION");
        }
        Actor a = new Actor(adminId, ActorRole.ADMIN);
        List<OrderItem> live = order.getItems().stream().filter(i -> i.getStatus() != OrderItemStatus.CANCELLED).toList();
        switch (next) {
            case CANCELLED -> {
                for (OrderItem i : live) {
                    FulfilmentStatus from = statusOf(i);
                    policy.check(ActorRole.ADMIN, typeOf(i), from, CANCELLED);
                    cancelItem(a, i, from, why);
                }
            }
            case PROCESSING -> {
                for (OrderItem i : live) {
                    if (i.getStatus() == OrderItemStatus.CREATED || i.getStatus() == OrderItemStatus.CONFIRMED) {
                        FulfilmentStatus from = statusOf(i);
                        moveItem(i, OrderItemStatus.PROCESSING);
                        i.setPackedAt(Instant.now());
                        orderItemRepository.saveAndFlush(i);
                        record(EntityType.ORDER_ITEM, i.getId(), order.getId(), from, PACKED, a, why, null);
                    }
                }
            }
            case SHIPPED -> {
                for (OrderItem i : live) {
                    if (statusOf(i).isShippedOrLater()) continue;
                    Shipment s = shipmentOf(i).orElse(null);
                    if (s != null) {
                        if (statusOf(s).isShippedOrLater()) continue;
                        forceDispatch(a, s, why);
                    } else {
                        FulfilmentStatus from = statusOf(i);
                        if (i.getStatus() != OrderItemStatus.PROCESSING) moveItem(i, OrderItemStatus.PROCESSING);
                        moveItem(i, OrderItemStatus.SHIPPED);
                        i.setShippedAt(Instant.now());
                        orderItemRepository.saveAndFlush(i);
                        Shipment created = sellerShipment(i, i.getCarrierName(), i.getTrackingUrl());
                        record(EntityType.ORDER_ITEM, i.getId(), order.getId(), from, SHIPPED, a, why, i);
                        record(EntityType.SHIPMENT, created.getId(), order.getId(), from, SHIPPED, a, why, i);
                    }
                }
            }
            case DELIVERED -> {
                Set<UUID> done = new HashSet<>();
                for (OrderItem i : live) {
                    if (i.getStatus() != OrderItemStatus.SHIPPED) continue;
                    Shipment s = shipmentOf(i).orElseGet(() -> sellerShipment(i, i.getCarrierName(), i.getTrackingUrl()));
                    if (!done.add(s.getId())) continue;
                    FulfilmentStatus from = statusOf(s);
                    if (from == SHIPPED || from == IN_TRANSIT || from == FAILED) moveShipment(s, ShipmentStatus.OUT_FOR_DELIVERY);
                    moveShipment(s, ShipmentStatus.DELIVERED);
                    s.setDeliveredAt(Instant.now());
                    shipmentRepository.saveAndFlush(s);
                    for (OrderItem si : liveItems(s)) {
                        moveItem(si, OrderItemStatus.DELIVERED);
                        orderItemRepository.saveAndFlush(si);
                        record(EntityType.ORDER_ITEM, si.getId(), order.getId(), from, DELIVERED, a, why, null);
                    }
                    record(EntityType.SHIPMENT, s.getId(), order.getId(), from, DELIVERED, a, why, null);
                }
                notifyCustomer(order, NotificationType.ORDER_DELIVERED, "Order " + order.getOrderNumber() + " was delivered",
                    "You can review it or request a return from your orders page.");
            }
            default -> throw new BusinessRuleException("Use the payment flow for " + next, "INVALID_STATE_TRANSITION");
        }
        syncOrder(order, a, why);
        if (order.getStatus() != next && order.getStatus().canTransitionTo(next)) setOrderStatus(order, next, a, why);
        return order;
    }

    private void forceDispatch(Actor a, Shipment s, String why) {
        Order order = orderRepository.findById(s.getOrderId()).orElseThrow();
        FulfilmentStatus from = statusOf(s);
        moveShipment(s, ShipmentStatus.PICKED_UP);
        shipmentRepository.saveAndFlush(s);
        Instant now = Instant.now();
        for (OrderItem i : liveItems(s)) {
            if (i.getStatus() != OrderItemStatus.PROCESSING) moveItem(i, OrderItemStatus.PROCESSING);
            moveItem(i, OrderItemStatus.SHIPPED);
            if (i.getTrackingNumber() == null) i.setTrackingNumber(s.getAwbNumber());
            i.setShippedAt(now);
            orderItemRepository.saveAndFlush(i);
            record(EntityType.ORDER_ITEM, i.getId(), order.getId(), from, SHIPPED, a, why, i);
        }
        record(EntityType.SHIPMENT, s.getId(), order.getId(), from, SHIPPED, a, why, null);
    }

    // ── Shared building blocks ──────────────────────────────────────────
    private void cancelItem(Actor a, OrderItem item, FulfilmentStatus from, String reason) {
        if (a.role() == ActorRole.SELLER && typeOf(item) == FulfilmentType.WAREHOUSE && inFulfilment(item)) {
            throw new BusinessRuleException("The warehouse has already started picking this item", "ALREADY_IN_FULFILMENT");
        }
        Order order = item.getOrder();
        moveItem(item, OrderItemStatus.CANCELLED);
        item.setCancelledAt(Instant.now());
        item.setCancelReason(trimToNull(reason));
        if (item.getReservationId() != null) {
            reservationRepository.findById(item.getReservationId())
                .ifPresent(r -> inventoryService.returnCancelledStock(r.getReservationKey(), order.getId()));
        }
        orderItemRepository.saveAndFlush(item);
        record(EntityType.ORDER_ITEM, item.getId(), order.getId(), from, CANCELLED, a, reason, null);
        shipmentOf(item).ifPresent(s -> {
            if (liveItems(s).isEmpty() && s.getStatus().canTransitionTo(ShipmentStatus.CANCELLED)) {
                FulfilmentStatus sf = from;
                s.setStatus(ShipmentStatus.CANCELLED);
                shipmentRepository.saveAndFlush(s);
                record(EntityType.SHIPMENT, s.getId(), order.getId(), sf, CANCELLED, a, reason, null);
            }
        });
        if (a.role() != ActorRole.CUSTOMER) {
            notifyCustomer(order, NotificationType.ORDER_UPDATE, "An item in order " + order.getOrderNumber() + " was cancelled",
                "If you paid for it, the amount is refunded to your original payment method.");
        }
        if (typeOf(item) == FulfilmentType.WAREHOUSE && a.role() != ActorRole.SELLER) {
            notifySeller(item.getSellerId(), "An item in order " + order.getOrderNumber() + " was cancelled", null);
        }
    }

    /**
     * Brings the order status in line with its items (one transaction with the item/shipment changes): all items
     * cancelled → CANCELLED (+ refund when paid); all shipped → SHIPPED; all delivered → DELIVERED; work started → PROCESSING.
     */
    private void syncOrder(Order order, Actor a, String reason) {
        List<OrderItem> items = order.getItems();
        List<OrderItem> live = items.stream().filter(i -> i.getStatus() != OrderItemStatus.CANCELLED).toList();
        OrderStatus current = order.getStatus();
        if (live.isEmpty()) {
            if (current.canTransitionTo(OrderStatus.CANCELLED)) {
                boolean paid = current == OrderStatus.PAID || current == OrderStatus.PROCESSING;
                setOrderStatus(order, OrderStatus.CANCELLED, a, reason);
                if (paid) refundService.refundCancelledOrder(order.getId(), a.id(), reason == null ? "Order cancelled" : reason);
            }
            return;
        }
        if (current != OrderStatus.PAID && current != OrderStatus.PROCESSING && current != OrderStatus.SHIPPED) return;
        Set<OrderItemStatus> st = live.stream().map(OrderItem::getStatus).collect(Collectors.toSet());
        OrderStatus target;
        if (st.stream().allMatch(s -> s == OrderItemStatus.DELIVERED || s == OrderItemStatus.RETURNED) && st.contains(OrderItemStatus.DELIVERED)) {
            target = OrderStatus.DELIVERED;
        } else if (st.stream().allMatch(s -> s == OrderItemStatus.SHIPPED || s == OrderItemStatus.DELIVERED || s == OrderItemStatus.RETURNED)) {
            target = OrderStatus.SHIPPED;
        } else if (st.stream().anyMatch(s -> s != OrderItemStatus.CREATED && s != OrderItemStatus.CONFIRMED)) {
            target = OrderStatus.PROCESSING;
        } else {
            return;
        }
        List<OrderStatus> path = List.of(OrderStatus.PAID, OrderStatus.PROCESSING, OrderStatus.SHIPPED, OrderStatus.DELIVERED);
        while (order.getStatus() != target && path.indexOf(order.getStatus()) < path.indexOf(target)) {
            OrderStatus step = path.get(path.indexOf(order.getStatus()) + 1);
            if (!order.getStatus().canTransitionTo(step)) break;
            setOrderStatus(order, step, a, reason);
        }
    }

    private void setOrderStatus(Order order, OrderStatus next, Actor a, String reason) {
        OrderStatus from = order.getStatus();
        order.setStatus(next);
        orderRepository.saveAndFlush(order);
        recordOrder(order.getId(), from, next, a, reason);
    }

    /** Scanner: every unit of the shipment has been picked (PLACED → PICKED), checked against the policy. */
    public void recordPicked(Actor a, Shipment s) {
        policy.check(a.role(), typeOf(s), PLACED, PICKED);
        record(EntityType.SHIPMENT, s.getId(), s.getOrderId(), PLACED, PICKED, a, null, null);
    }

    /** History row for an order-level change (also used by payment and order services). */
    public void recordOrder(UUID orderId, OrderStatus from, OrderStatus to, Actor a, String reason) {
        historyRepository.save(StatusHistory.builder().entityType(EntityType.ORDER).entityId(orderId).orderId(orderId)
            .fromStatus(from == null ? null : from.name()).toStatus(to.name()).actorId(a.id()).actorRole(a.role())
            .reason(trimToNull(reason)).build());
    }

    /** History row for a raw shipment change outside the fulfilment vocabulary (e.g. delivery partner assigned). */
    public void recordShipmentEvent(Shipment s, String from, String to, Actor a, String reason) {
        historyRepository.save(StatusHistory.builder().entityType(EntityType.SHIPMENT).entityId(s.getId()).orderId(s.getOrderId())
            .fromStatus(from).toStatus(to).actorId(a.id()).actorRole(a.role()).reason(trimToNull(reason)).build());
    }

    private void record(EntityType type, UUID entityId, UUID orderId, FulfilmentStatus from, FulfilmentStatus to, Actor a,
                        String reason, OrderItem tracking) {
        historyRepository.save(StatusHistory.builder().entityType(type).entityId(entityId).orderId(orderId)
            .fromStatus(from == null ? null : from.name()).toStatus(to.name()).actorId(a.id()).actorRole(a.role())
            .reason(trimToNull(reason))
            .carrierName(tracking == null ? null : tracking.getCarrierName())
            .trackingNumber(tracking == null ? null : tracking.getTrackingNumber())
            .trackingUrl(tracking == null ? null : tracking.getTrackingUrl())
            .build());
    }

    /** One shipment per seller-shipped item, already with the courier (PICKED_UP). */
    private Shipment sellerShipment(OrderItem item, String carrier, String trackingUrl) {
        Order order = item.getOrder();
        Shipment s = Shipment.builder().orderId(order.getId()).sellerId(item.getSellerId()).warehouseId(null)
            .awbNumber(WmsInboundOps.number("AWB")).status(ShipmentStatus.CREATED)
            .carrierName(carrier == null ? "SELLER_COURIER" : carrier).trackingUrl(trackingUrl)
            .shippingAddressSnapshot(order.getShippingAddressSnapshot()).isCod(false).codAmountPaisa(0L).build();
        s.getItems().add(ShipmentItem.builder().shipment(s).orderItemId(item.getId()).variantId(item.getVariantId()).qty(item.getQty()).build());
        moveShipment(s, ShipmentStatus.PICKED_UP);
        return shipmentRepository.saveAndFlush(s);
    }

    /** Walks the shipment state machine to {@code target} (CREATED → ASSIGNED → PICKED_UP …); 409 when not reachable. */
    private static void moveShipment(Shipment s, ShipmentStatus target) {
        if (s.getStatus() == target) return;
        if (s.getStatus() == ShipmentStatus.CREATED && target == ShipmentStatus.PICKED_UP) s.setStatus(ShipmentStatus.ASSIGNED);
        if (!s.getStatus().canTransitionTo(target)) {
            throw new BusinessRuleException("Cannot move shipment from " + s.getStatus() + " to " + target, "INVALID_SHIPMENT_TRANSITION");
        }
        s.setStatus(target);
    }

    private static void moveItem(OrderItem item, OrderItemStatus target) {
        if (item.getStatus() == target) return;
        if (!item.getStatus().canTransitionTo(target)) {
            throw new BusinessRuleException("Cannot move item from " + item.getStatus() + " to " + target, "INVALID_ITEM_TRANSITION");
        }
        item.setStatus(target);
    }

    private void validate(Set<Requirement> requires, TransitionRequest req, boolean fromScanner, Actor a) {
        if (requires.contains(Requirement.SCAN) && !fromScanner) throw useScanner();
        if (requires.contains(Requirement.REASON)) requireReason(req.reason());
        if (requires.contains(Requirement.TRACKING)) {
            if (trimToNull(req.carrierName()) == null || req.carrierName().trim().length() < 2) {
                throw new RequestValidationException("Enter the courier", "COURIER_REQUIRED");
            }
            if (trimToNull(req.trackingNumber()) == null) throw new RequestValidationException("Enter the tracking number", "TRACKING_REQUIRED");
        }
        if (requires.contains(Requirement.OTP) && trimToNull(req.otp()) == null) {
            throw new RequestValidationException("Enter the delivery OTP", "OTP_REQUIRED");
        }
        if (requires.contains(Requirement.REASON) || a.role() == ActorRole.ADMIN) return;
        // FAILED always needs a reason, whoever records it
        if (req.to() == FAILED) requireReason(req.reason());
    }

    private static String requireReason(String reason) {
        String r = trimToNull(reason);
        if (r == null || r.length() < 3) throw new RequestValidationException("Give a reason (at least 3 characters)", "REASON_REQUIRED");
        return r;
    }

    private void checkOtp(Shipment s, String otp) {
        int attempts = s.getOtpAttempts() == null ? 0 : s.getOtpAttempts();
        int max = s.getMaxOtpAttempts() == null ? 3 : s.getMaxOtpAttempts();
        if (attempts >= max) throw new BusinessRuleException("Maximum delivery OTP attempts exceeded. Contact support.", "OTP_ATTEMPTS_EXCEEDED");
        if (s.getDeliveryOtp() == null || otp == null || !s.getDeliveryOtp().equals(otp.trim())) {
            s.setOtpAttempts(attempts + 1);
            shipmentRepository.saveAndFlush(s);
            throw new OtpMismatchException("Invalid delivery OTP. Remaining attempts: " + (max - attempts - 1));
        }
    }

    private static void checkVersion(Long expected, Long actual) {
        if (expected != null && actual != null && !expected.equals(actual)) {
            throw new BusinessRuleException("Someone else just updated this. Refresh and try again.", "CONCURRENT_UPDATE");
        }
    }

    private static void requirePaid(Order order) {
        if (order == null || (order.getStatus() != OrderStatus.PAID && order.getStatus() != OrderStatus.PROCESSING
            && order.getStatus() != OrderStatus.SHIPPED)) {
            throw new BusinessRuleException("Only paid orders can be fulfilled", "ORDER_NOT_PAID");
        }
    }

    private static boolean paidFor(OrderItem item) {
        Order o = item.getOrder();
        return o != null && (o.getStatus() == OrderStatus.PAID || o.getStatus() == OrderStatus.PROCESSING || o.getStatus() == OrderStatus.SHIPPED);
    }

    /** Warehouse-fulfilled item already on a live pick list. */
    public boolean inFulfilment(OrderItem item) {
        if (item.getFulfillmentWarehouseId() == null || item.getId() == null) return false;
        Integer n = jdbc.queryForObject("""
            SELECT COUNT(*) FROM warehouse_schema.picklist_items pi JOIN warehouse_schema.picklists p ON p.id = pi.picklist_id
            WHERE pi.order_item_id = ? AND p.status <> 'CANCELLED'
            """, Integer.class, item.getId());
        return n != null && n > 0;
    }

    private static BusinessRuleException useScanner() {
        return new BusinessRuleException("Picking and packing are recorded with the warehouse scanner (Outbound → Pick / Pack)", "USE_SCANNER");
    }

    private OrderItem item(UUID id) {
        return orderItemRepository.findById(id).orElseThrow(() -> new ResourceNotFoundException("Order item", id.toString()));
    }

    private Shipment shipment(UUID id) {
        return shipmentRepository.findById(id).orElseThrow(() -> new ResourceNotFoundException("Shipment", id.toString()));
    }

    // ── Notifications (existing in-app notifications) ───────────────────
    private void notifyCustomer(Order order, NotificationType type, String title, String body) {
        safely(() -> notificationHub.notifyInApp(order.getCustomerId(), type, title, body));
    }

    private void notifySellerOf(Shipment s, Actor a, String title, String body) {
        if (s.getWarehouseId() != null && a.role() != ActorRole.SELLER) notifySeller(s.getSellerId(), title, body);
    }

    private void notifySeller(UUID sellerId, String title, String body) {
        if (sellerId == null) return;
        sellerRepository.findById(sellerId).ifPresent(seller ->
            safely(() -> notificationHub.notifyInApp(seller.getUserId(), NotificationType.ORDER_UPDATE, title, body == null ? title : body)));
    }

    private static void safely(Runnable r) {
        try {
            r.run();
        } catch (RuntimeException e) {
            log.warn("Status notification skipped: {}", e.getMessage());
        }
    }

    private static String trackingLine(String carrier, String tracking) {
        if (tracking == null) return "It's on its way.";
        return (carrier == null || "INTERNAL_FLEET".equals(carrier) || "SELLER_COURIER".equals(carrier) ? "Tracking" : carrier) + " · " + tracking;
    }

    private static String trimToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    // ── History ─────────────────────────────────────────────────────────
    private static final Set<String> CUSTOMER_STATUSES = new HashSet<>();

    static {
        for (FulfilmentStatus f : FulfilmentStatus.values()) CUSTOMER_STATUSES.add(f.name());
        for (OrderStatus o : OrderStatus.values()) CUSTOMER_STATUSES.add(o.name());
    }

    @Transactional(readOnly = true)
    public List<HistoryEntry> orderHistory(UserPrincipal p, UUID orderId) {
        requireAuth(p);
        Order order = orderRepository.findById(orderId).orElseThrow(() -> new ResourceNotFoundException("Order", orderId.toString()));
        List<StatusHistory> rows = historyRepository.findByOrderIdOrderByCreatedAtAscIdAsc(orderId);
        if (CurrentSellerService.isAdmin(p)) return full(rows, true);
        if (p.getId().equals(order.getCustomerId())) return customerTimeline(rows);
        Set<UUID> visible = new HashSet<>();
        UUID sellerId = sellerId(p);
        UUID warehouse = staffWarehouse(p);
        for (OrderItem i : order.getItems()) {
            boolean mine = (sellerId != null && sellerId.equals(i.getSellerId()))
                || (warehouse != null && warehouse.equals(i.getFulfillmentWarehouseId()));
            if (mine) {
                visible.add(i.getId());
                shipmentOf(i).ifPresent(s -> visible.add(s.getId()));
            }
        }
        if (visible.isEmpty()) throw new ResourceNotFoundException("Order", orderId.toString());
        return full(rows.stream().filter(r -> r.getEntityType() == EntityType.ORDER || visible.contains(r.getEntityId())).toList(), false);
    }

    @Transactional(readOnly = true)
    public List<HistoryEntry> itemHistory(UserPrincipal p, UUID itemId) {
        OrderItem item = item(itemId);
        Actor a = actorForItem(p, item);
        Set<UUID> ids = new HashSet<>(List.of(item.getId()));
        shipmentOf(item).ifPresent(s -> ids.add(s.getId()));
        return scoped(a, item.getOrder().getId(), ids);
    }

    @Transactional(readOnly = true)
    public List<HistoryEntry> shipmentHistory(UserPrincipal p, UUID shipmentId) {
        Shipment s = shipment(shipmentId);
        Actor a = actorForShipment(p, s);
        Set<UUID> ids = new HashSet<>(List.of(s.getId()));
        s.getItems().forEach(i -> ids.add(i.getOrderItemId()));
        return scoped(a, s.getOrderId(), ids);
    }

    private List<HistoryEntry> scoped(Actor a, UUID orderId, Set<UUID> ids) {
        List<StatusHistory> rows = historyRepository.findByOrderIdOrderByCreatedAtAscIdAsc(orderId).stream()
            .filter(r -> r.getEntityType() == EntityType.ORDER || ids.contains(r.getEntityId())).toList();
        if (a.role() == ActorRole.CUSTOMER) return customerTimeline(rows);
        return full(rows, a.role() == ActorRole.ADMIN);
    }

    private List<HistoryEntry> full(List<StatusHistory> rows, boolean withNames) {
        Map<UUID, String> names = withNames
            ? userRepository.findAllById(rows.stream().map(StatusHistory::getActorId).filter(Objects::nonNull).collect(Collectors.toSet()))
                .stream().collect(Collectors.toMap(u -> u.getId(), u -> u.getName() == null ? "—" : u.getName()))
            : Map.of();
        return rows.stream().map(r -> new HistoryEntry(r.getId(), r.getEntityType().name(), r.getEntityId(), r.getFromStatus(), r.getToStatus(),
            r.getActorRole().name(), r.getActorId() == null ? null : names.get(r.getActorId()), r.getReason(), r.getCarrierName(),
            r.getTrackingNumber(), r.getTrackingUrl(), r.getCreatedAt())).toList();
    }

    /** Customer view: no reasons, actors or internal events; one entry per step. */
    private static List<HistoryEntry> customerTimeline(List<StatusHistory> rows) {
        List<HistoryEntry> out = new ArrayList<>();
        Map<String, Instant> seen = new HashMap<>();
        for (StatusHistory r : rows) {
            if (!CUSTOMER_STATUSES.contains(r.getToStatus())) continue;
            if ("PAYMENT_PENDING".equals(r.getToStatus()) || "PROCESSING".equals(r.getToStatus())) continue;
            Instant last = seen.get(r.getToStatus());
            if (last != null && Duration.between(last, r.getCreatedAt()).abs().toMinutes() < 2) continue;
            seen.put(r.getToStatus(), r.getCreatedAt());
            out.add(new HistoryEntry(r.getId(), r.getEntityType() == EntityType.ORDER ? "ORDER" : "SHIPMENT", null, null, r.getToStatus(),
                null, null, null, r.getCarrierName(), r.getTrackingNumber(), r.getTrackingUrl(), r.getCreatedAt()));
        }
        return out;
    }

    /** Wrong delivery OTP: the attempt counter is kept (no rollback). */
    public static class OtpMismatchException extends BusinessRuleException {
        public OtpMismatchException(String message) {
            super(message, "INVALID_DELIVERY_OTP");
        }
    }
}
