package com.ecommerce.marketplace.delivery.service;

import com.ecommerce.marketplace.common.exception.BusinessRuleException;
import com.ecommerce.marketplace.delivery.model.Shipment;
import com.ecommerce.marketplace.delivery.model.ShipmentStatus;
import com.ecommerce.marketplace.delivery.repository.ShipmentItemRepository;
import com.ecommerce.marketplace.delivery.repository.ShipmentRepository;
import com.ecommerce.marketplace.fulfilment.model.ActorRole;
import com.ecommerce.marketplace.fulfilment.model.FulfilmentStatus;
import com.ecommerce.marketplace.fulfilment.service.FulfilmentService;
import com.ecommerce.marketplace.notification.service.NotificationHub;
import com.ecommerce.marketplace.order.repository.OrderRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Delivery-partner endpoints only check the assignment and hand the step to the shared transition policy
 * (FulfilmentService); the policy, OTP and order sync are covered by StatusTransitionIntegrationTest.
 */
@ExtendWith(MockitoExtension.class)
class ShipmentServiceTest {

    @Mock private ShipmentRepository shipmentRepository;
    @Mock private ShipmentItemRepository shipmentItemRepository;
    @Mock private OrderRepository orderRepository;
    @Mock private NotificationHub notificationHub;
    @Mock private FulfilmentService fulfilmentService;

    @InjectMocks private ShipmentService shipmentService;

    private UUID shipmentId;
    private UUID partnerId;
    private Shipment shipment;

    @BeforeEach
    void setUp() {
        shipmentId = UUID.randomUUID();
        partnerId = UUID.randomUUID();
        shipment = Shipment.builder().id(shipmentId).orderId(UUID.randomUUID()).awbNumber("AWB-TEST-1234")
            .status(ShipmentStatus.PICKED_UP).deliveryPartnerId(partnerId).items(new ArrayList<>()).build();
        lenient().when(shipmentRepository.findById(shipmentId)).thenReturn(Optional.of(shipment));
    }

    @Test
    @DisplayName("Delivery with OTP goes through the policy as the assigned delivery partner")
    void deliverDelegatesWithOtp() {
        shipmentService.verifyDeliveryOtp(partnerId, shipmentId, "4321");
        ArgumentCaptor<FulfilmentService.Actor> actor = ArgumentCaptor.forClass(FulfilmentService.Actor.class);
        ArgumentCaptor<FulfilmentService.TransitionRequest> req = ArgumentCaptor.forClass(FulfilmentService.TransitionRequest.class);
        verify(fulfilmentService).transitionShipmentAs(actor.capture(), eq(shipmentId), req.capture(), eq(false));
        assertEquals(ActorRole.DELIVERY_PARTNER, actor.getValue().role());
        assertEquals(partnerId, actor.getValue().id());
        assertEquals(FulfilmentStatus.DELIVERED, req.getValue().to());
        assertEquals("4321", req.getValue().otp());
    }

    @Test
    @DisplayName("Out for delivery and failure carry the right target status and reason")
    void outForDeliveryAndFailDelegate() {
        shipmentService.markOutForDelivery(partnerId, shipmentId);
        shipmentService.failDelivery(partnerId, shipmentId, "Customer not home");
        ArgumentCaptor<FulfilmentService.TransitionRequest> req = ArgumentCaptor.forClass(FulfilmentService.TransitionRequest.class);
        verify(fulfilmentService, times(2)).transitionShipmentAs(any(), eq(shipmentId), req.capture(), eq(false));
        assertEquals(FulfilmentStatus.OUT_FOR_DELIVERY, req.getAllValues().get(0).to());
        assertEquals(FulfilmentStatus.FAILED, req.getAllValues().get(1).to());
        assertEquals("Customer not home", req.getAllValues().get(1).reason());
    }

    @Test
    @DisplayName("A partner who isn't assigned can't change the shipment")
    void unassignedPartnerIsRejected() {
        BusinessRuleException ex = assertThrows(BusinessRuleException.class,
            () -> shipmentService.markOutForDelivery(UUID.randomUUID(), shipmentId));
        assertEquals("FORBIDDEN", ex.getErrorCode());
        verifyNoInteractions(fulfilmentService);
    }
}
