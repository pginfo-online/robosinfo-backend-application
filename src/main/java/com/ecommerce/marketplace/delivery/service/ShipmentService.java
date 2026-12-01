package com.ecommerce.marketplace.delivery.service;

import com.ecommerce.marketplace.common.dto.PageResponse;
import com.ecommerce.marketplace.common.exception.BusinessRuleException;
import com.ecommerce.marketplace.common.exception.ResourceNotFoundException;
import com.ecommerce.marketplace.delivery.dto.ShipmentItemResponse;
import com.ecommerce.marketplace.delivery.dto.ShipmentResponse;
import com.ecommerce.marketplace.delivery.model.Shipment;
import com.ecommerce.marketplace.delivery.model.ShipmentItem;
import com.ecommerce.marketplace.delivery.model.ShipmentStatus;
import com.ecommerce.marketplace.delivery.repository.ShipmentItemRepository;
import com.ecommerce.marketplace.delivery.repository.ShipmentRepository;
import com.ecommerce.marketplace.order.model.Order;
import com.ecommerce.marketplace.order.model.OrderItem;
import com.ecommerce.marketplace.order.model.OrderStatus;
import com.ecommerce.marketplace.order.repository.OrderRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class ShipmentService {

    private final ShipmentRepository shipmentRepository;
    private final ShipmentItemRepository shipmentItemRepository;
    private final OrderRepository orderRepository;
    private final com.ecommerce.marketplace.notification.service.NotificationHub notificationHub;
    private final com.ecommerce.marketplace.fulfilment.service.FulfilmentService fulfilmentService;

    @Transactional
    public List<ShipmentResponse> createShipmentsForOrder(Order order) {
        List<Shipment> existing = shipmentRepository.findByOrderId(order.getId());
        if (!existing.isEmpty()) {
            return existing.stream().map(this::toResponse).collect(Collectors.toList());
        }

        // Group order items by sellerId (and warehouseId)
        Map<UUID, List<OrderItem>> itemsBySeller = order.getItems().stream()
            .collect(Collectors.groupingBy(OrderItem::getSellerId));

        List<Shipment> createdShipments = new ArrayList<>();

        for (Map.Entry<UUID, List<OrderItem>> entry : itemsBySeller.entrySet()) {
            UUID sellerId = entry.getKey();
            List<OrderItem> items = entry.getValue();

            UUID warehouseId = items.get(0).getFulfillmentWarehouseId();
            String awb = generateAwbNumber();

            Shipment shipment = Shipment.builder()
                .orderId(order.getId())
                .sellerId(sellerId)
                .warehouseId(warehouseId)
                .awbNumber(awb)
                .status(ShipmentStatus.CREATED)
                .carrierName("INTERNAL_FLEET")
                .shippingAddressSnapshot(order.getShippingAddressSnapshot())
                .isCod(false)
                .codAmountPaisa(0L)
                .build();

            shipment = shipmentRepository.save(shipment);

            for (OrderItem orderItem : items) {
                ShipmentItem shipmentItem = ShipmentItem.builder()
                    .shipment(shipment)
                    .orderItemId(orderItem.getId())
                    .variantId(orderItem.getVariantId())
                    .qty(orderItem.getQty())
                    .build();
                shipment.getItems().add(shipmentItem);
            }

            shipment = shipmentRepository.save(shipment);
            createdShipments.add(shipment);
        }

        log.info("Created {} shipments for order {}", createdShipments.size(), order.getOrderNumber());
        return createdShipments.stream().map(this::toResponse).collect(Collectors.toList());
    }

    @Transactional
    public ShipmentResponse assignDeliveryPartner(UUID shipmentId, UUID deliveryPartnerId) {
        Shipment shipment = getShipmentOrThrow(shipmentId);

        if (shipment.getStatus() != ShipmentStatus.CREATED && shipment.getStatus() != ShipmentStatus.ASSIGNED) {
            throw new BusinessRuleException(
                "Cannot assign partner to shipment in status " + shipment.getStatus(),
                "INVALID_SHIPMENT_STATUS"
            );
        }

        String fromStatus = shipment.getStatus().name();
        shipment.setDeliveryPartnerId(deliveryPartnerId);
        shipment.setStatus(ShipmentStatus.ASSIGNED);
        fulfilmentService.recordShipmentEvent(shipment, fromStatus, "PARTNER_ASSIGNED",
            new com.ecommerce.marketplace.fulfilment.service.FulfilmentService.Actor(currentUserId(), com.ecommerce.marketplace.fulfilment.model.ActorRole.ADMIN), null);
        shipment = shipmentRepository.save(shipment);

        log.info("Assigned shipment {} (AWB: {}) to partner {}", shipmentId, shipment.getAwbNumber(), deliveryPartnerId);
        return toResponse(shipment);
    }

    // Delivery-partner steps go through the shared transition policy (assigned partner only; OTP for delivery).
    private static final java.util.function.Function<UUID, com.ecommerce.marketplace.fulfilment.service.FulfilmentService.Actor> PARTNER =
        id -> new com.ecommerce.marketplace.fulfilment.service.FulfilmentService.Actor(id, com.ecommerce.marketplace.fulfilment.model.ActorRole.DELIVERY_PARTNER);

    @Transactional
    public ShipmentResponse pickupShipment(UUID partnerId, UUID shipmentId) {
        return partnerStep(partnerId, shipmentId, com.ecommerce.marketplace.fulfilment.service.FulfilmentService.TransitionRequest
            .to(com.ecommerce.marketplace.fulfilment.model.FulfilmentStatus.SHIPPED, null));
    }

    @Transactional
    public ShipmentResponse markOutForDelivery(UUID partnerId, UUID shipmentId) {
        return partnerStep(partnerId, shipmentId, com.ecommerce.marketplace.fulfilment.service.FulfilmentService.TransitionRequest
            .to(com.ecommerce.marketplace.fulfilment.model.FulfilmentStatus.OUT_FOR_DELIVERY, null));
    }

    @Transactional(noRollbackFor = com.ecommerce.marketplace.fulfilment.service.FulfilmentService.OtpMismatchException.class)
    public ShipmentResponse verifyDeliveryOtp(UUID partnerId, UUID shipmentId, String otp) {
        return partnerStep(partnerId, shipmentId, new com.ecommerce.marketplace.fulfilment.service.FulfilmentService.TransitionRequest(
            com.ecommerce.marketplace.fulfilment.model.FulfilmentStatus.DELIVERED, null, null, null, null, otp, null));
    }

    @Transactional
    public ShipmentResponse failDelivery(UUID partnerId, UUID shipmentId, String reason) {
        return partnerStep(partnerId, shipmentId, com.ecommerce.marketplace.fulfilment.service.FulfilmentService.TransitionRequest
            .to(com.ecommerce.marketplace.fulfilment.model.FulfilmentStatus.FAILED, reason));
    }

    private ShipmentResponse partnerStep(UUID partnerId, UUID shipmentId,
                                         com.ecommerce.marketplace.fulfilment.service.FulfilmentService.TransitionRequest req) {
        Shipment shipment = getShipmentOrThrow(shipmentId);
        validatePartnerOwnership(shipment, partnerId);
        fulfilmentService.transitionShipmentAs(PARTNER.apply(partnerId), shipmentId, req, false);
        return toResponse(getShipmentOrThrow(shipmentId));
    }

    @Transactional(readOnly = true)
    public ShipmentResponse getShipmentById(UUID shipmentId) {
        return toResponse(getShipmentOrThrow(shipmentId));
    }

    @Transactional(readOnly = true)
    public List<ShipmentResponse> getShipmentsByOrderId(UUID orderId) {
        return shipmentRepository.findByOrderId(orderId).stream()
            .map(this::toResponse)
            .collect(Collectors.toList());
    }

    @Transactional(readOnly = true)
    public PageResponse<ShipmentResponse> getPartnerShipments(UUID partnerId, ShipmentStatus status, Pageable pageable) {
        Page<Shipment> page = status != null
            ? shipmentRepository.findByDeliveryPartnerIdAndStatus(partnerId, status, pageable)
            : shipmentRepository.findByDeliveryPartnerId(partnerId, pageable);

        List<ShipmentResponse> data = page.getContent().stream()
            .map(this::toResponse)
            .collect(Collectors.toList());

        return new PageResponse<>(data, page.getTotalElements(), null, page.hasNext());
    }

    private static UUID currentUserId() {
        var auth = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getPrincipal() instanceof com.ecommerce.marketplace.identity.security.UserPrincipal up ? up.getId() : null;
    }

    private Shipment getShipmentOrThrow(UUID shipmentId) {
        return shipmentRepository.findById(shipmentId)
            .orElseThrow(() -> new ResourceNotFoundException("Shipment", shipmentId.toString()));
    }

    private void validatePartnerOwnership(Shipment shipment, UUID partnerId) {
        if (shipment.getDeliveryPartnerId() == null || !shipment.getDeliveryPartnerId().equals(partnerId)) {
            throw new BusinessRuleException("Shipment is not assigned to this delivery partner", "FORBIDDEN");
        }
    }

    public ShipmentResponse toResponse(Shipment s) {
        List<ShipmentItemResponse> itemResponses = s.getItems() != null
            ? s.getItems().stream().map(i -> ShipmentItemResponse.builder()
                .id(i.getId())
                .orderItemId(i.getOrderItemId())
                .variantId(i.getVariantId())
                .qty(i.getQty())
                .build()).collect(Collectors.toList())
            : Collections.emptyList();

        return ShipmentResponse.builder()
            .id(s.getId())
            .orderId(s.getOrderId())
            .sellerId(s.getSellerId())
            .warehouseId(s.getWarehouseId())
            .awbNumber(s.getAwbNumber())
            .status(s.getStatus())
            .carrierName(s.getCarrierName())
            .trackingUrl(s.getTrackingUrl())
            .deliveryPartnerId(s.getDeliveryPartnerId())
            .deliveryOtp(s.getDeliveryOtp())
            .otpAttempts(s.getOtpAttempts())
            .estimatedDeliveryAt(s.getEstimatedDeliveryAt())
            .deliveredAt(s.getDeliveredAt())
            .failedReason(s.getFailedReason())
            .recipientName(s.getRecipientName())
            .recipientPhone(s.getRecipientPhone())
            .shippingAddressSnapshot(s.getShippingAddressSnapshot())
            .codAmountPaisa(s.getCodAmountPaisa())
            .isCod(s.getIsCod())
            .items(itemResponses)
            .createdAt(s.getCreatedAt())
            .updatedAt(s.getUpdatedAt())
            .build();
    }

    private String generateAwbNumber() {
        String dateStr = LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE);
        int rand = ThreadLocalRandom.current().nextInt(100000, 999999);
        return "AWB-" + dateStr + "-" + rand;
    }
}
