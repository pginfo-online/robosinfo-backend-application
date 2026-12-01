package com.ecommerce.marketplace.payment;

import com.ecommerce.marketplace.common.exception.PaymentGatewayException;
import com.ecommerce.marketplace.order.model.Order;
import com.ecommerce.marketplace.order.model.OrderStatus;
import com.ecommerce.marketplace.order.repository.OrderRepository;
import com.ecommerce.marketplace.order.service.OrderService;
import com.ecommerce.marketplace.payment.dto.CreatePaymentIntentRequest;
import com.ecommerce.marketplace.payment.repository.PaymentIntentRepository;
import com.ecommerce.marketplace.payment.repository.RefundRepository;
import com.ecommerce.marketplace.payment.repository.WebhookEventRepository;
import com.ecommerce.marketplace.payment.service.PaymentService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.razorpay.RazorpayClient;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** Without Razorpay keys (and mock mode off, as in dev/prod) a payment is refused with 503 instead of a fake order. */
class PaymentServiceNoKeysTest {

    @Test
    void missingKeysRefuseThePaymentInsteadOfCreatingAMockOrder() {
        PaymentIntentRepository intents = mock(PaymentIntentRepository.class);
        OrderRepository orders = mock(OrderRepository.class);
        OrderService orderService = mock(OrderService.class);
        PaymentService service = new PaymentService(intents, mock(RefundRepository.class), mock(WebhookEventRepository.class),
            orders, orderService, mock(RazorpayClient.class), new ObjectMapper());
        ReflectionTestUtils.setField(service, "razorpayKeyId", "");
        ReflectionTestUtils.setField(service, "razorpayKeySecret", "");
        ReflectionTestUtils.setField(service, "allowMock", false);

        UUID orderId = UUID.randomUUID();
        Order order = new Order();
        order.setId(orderId);
        order.setOrderNumber("ORD-TEST");
        order.setStatus(OrderStatus.CREATED);
        order.setTotalPaisa(10000L);
        when(intents.findByIdempotencyKey(any())).thenReturn(Optional.empty());
        when(orders.findById(orderId)).thenReturn(Optional.of(order));

        assertThatThrownBy(() -> service.createPaymentIntent(new CreatePaymentIntentRequest(orderId, UUID.randomUUID())))
            .isInstanceOfSatisfying(PaymentGatewayException.class, e -> {
                assertThat(e.getErrorCode()).isEqualTo("PAYMENT_GATEWAY_NOT_CONFIGURED");
                assertThat(e.getHttpStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
            });
        verify(intents, never()).save(any());
        verify(orderService, never()).updateOrderStatus(any(), any());
    }
}
