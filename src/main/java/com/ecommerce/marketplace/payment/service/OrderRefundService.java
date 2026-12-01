package com.ecommerce.marketplace.payment.service;

import com.ecommerce.marketplace.common.exception.PaymentGatewayException;
import com.ecommerce.marketplace.payment.model.PaymentIntent;
import com.ecommerce.marketplace.payment.model.PaymentStatus;
import com.ecommerce.marketplace.payment.model.Refund;
import com.ecommerce.marketplace.payment.model.RefundStatus;
import com.ecommerce.marketplace.payment.repository.PaymentIntentRepository;
import com.ecommerce.marketplace.payment.repository.RefundRepository;
import com.razorpay.RazorpayClient;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.json.JSONObject;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;

/**
 * Refunds the captured payment of a fully cancelled order through Razorpay (TEST keys from env). Without keys a refund
 * is only simulated when {@code app.razorpay.allow-mock=true} (tests); otherwise the cancellation fails with 503 so a
 * paid order is never marked cancelled without its money going back.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderRefundService {

    private final PaymentIntentRepository paymentIntentRepository;
    private final RefundRepository refundRepository;
    private final RazorpayClient razorpayClient;

    @Value("${app.razorpay.key-id:}")
    private String keyId;

    @Value("${app.razorpay.key-secret:}")
    private String keySecret;

    @Value("${app.razorpay.allow-mock:false}")
    private boolean allowMock;

    /** Refunds every captured payment of the order in full. Returns the refunded amount in paisa (0 when unpaid). */
    @Transactional
    public long refundCancelledOrder(UUID orderId, UUID initiatedBy, String reason) {
        long total = 0;
        for (PaymentIntent intent : paymentIntentRepository.findByOrderId(orderId)) {
            if (intent.getStatus() != PaymentStatus.CAPTURED) continue;
            String refundId;
            boolean configured = razorpayClient != null && keyId != null && !keyId.isBlank() && !keyId.contains("placeholder")
                && keySecret != null && !keySecret.isBlank() && !keySecret.contains("placeholder");
            if (configured && intent.getRazorpayPaymentId() != null) {
                try {
                    JSONObject body = new JSONObject().put("amount", intent.getAmountPaisa())
                        .put("notes", new JSONObject().put("reason", reason == null ? "Order cancelled" : reason));
                    com.razorpay.Refund r = razorpayClient.payments.refund(intent.getRazorpayPaymentId(), body);
                    refundId = r.get("id");
                } catch (Exception e) {
                    log.error("Razorpay refund failed for order {}: {}", orderId, e.getMessage());
                    throw new PaymentGatewayException("The refund couldn't be started, so the order wasn't cancelled. Please try again.", e);
                }
            } else if (allowMock) {
                refundId = "rfnd_mock_" + UUID.randomUUID().toString().replace("-", "").substring(0, 14);
            } else {
                throw PaymentGatewayException.notConfigured();
            }
            refundRepository.save(Refund.builder()
                .paymentIntentId(intent.getId()).orderId(orderId).amountPaisa(intent.getAmountPaisa())
                .reason(reason == null ? "Order cancelled" : reason).status(RefundStatus.PROCESSED).razorpayRefundId(refundId)
                .idempotencyKey(UUID.randomUUID()).initiatedBy(initiatedBy).completedAt(Instant.now()).build());
            intent.setStatus(PaymentStatus.REFUNDED);
            paymentIntentRepository.save(intent);
            total += intent.getAmountPaisa();
            log.info("Refunded {} paisa for cancelled order {} ({})", intent.getAmountPaisa(), orderId, refundId);
        }
        return total;
    }
}
