package com.ecommerce.marketplace.payment;

import com.ecommerce.marketplace.catalog.model.Category;
import com.ecommerce.marketplace.catalog.repository.CategoryRepository;
import com.ecommerce.marketplace.order.model.OrderStatus;
import com.ecommerce.marketplace.order.repository.OrderRepository;
import com.ecommerce.marketplace.payment.model.PaymentIntent;
import com.ecommerce.marketplace.payment.model.PaymentStatus;
import com.ecommerce.marketplace.payment.repository.PaymentIntentRepository;
import com.ecommerce.marketplace.seller.model.SellerStatus;
import com.ecommerce.marketplace.seller.repository.SellerRepository;
import com.ecommerce.marketplace.testsupport.IntegrationTestBase;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.razorpay.OrderClient;
import com.razorpay.RazorpayClient;
import com.razorpay.RazorpayException;
import org.json.JSONObject;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Payment gateway with real (test) keys configured: Razorpay's API is stubbed, everything else is real
 * (Postgres + Redis via Testcontainers, never the live database). Covers: gateway failure surfaces as 502 instead of
 * a fake order, a correctly signed payment marks the order PAID, forged signatures and leftover mock orders are refused,
 * and another customer can't verify someone else's payment.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestPropertySource(properties = {
    "app.razorpay.key-id=rzp_test_UnitTestKey01",
    "app.razorpay.key-secret=unit_test_secret_value_xx"
})
class PaymentGatewayIntegrationTest extends IntegrationTestBase {

    private static final String SECRET = "unit_test_secret_value_xx";
    private static final AtomicInteger PHONE = new AtomicInteger(820000000);
    private static final String PW = "Secret@123";

    @Autowired TestRestTemplate http;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired CategoryRepository categories;
    @Autowired SellerRepository sellers;
    @Autowired OrderRepository orders;
    @Autowired PaymentIntentRepository intents;
    @MockitoBean RazorpayClient razorpay;

    OrderClient orderClient;
    UUID categoryId;

    @BeforeAll
    void setUp() {
        categoryId = categories.save(Category.builder().name("Pay Cat").slug("pay-cat-" + UUID.randomUUID()).build()).getId();
    }

    @BeforeEach
    void stubGateway() {
        orderClient = mock(OrderClient.class);
        razorpay.orders = orderClient;
    }

    @Test
    void gatewayFailureReturns502AndCreatesNoFakeOrder() throws Exception {
        when(orderClient.create(any())).thenThrow(new RazorpayException("Authentication failed"));
        String token = customer();
        String orderId = placeOrder(token);

        ResponseEntity<String> res = intent(token, orderId);
        assertThat(res.getStatusCode().value()).as(res.getBody()).isEqualTo(502);
        assertThat(res.getBody()).contains("PAYMENT_GATEWAY_ERROR");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM payment_schema.payment_intents WHERE order_id = ?::uuid", Integer.class, orderId)).isZero();
        assertThat(orders.findById(UUID.fromString(orderId)).orElseThrow().getStatus()).isEqualTo(OrderStatus.CREATED);
    }

    @Test
    void signedPaymentMarksOrderPaidAndForgeriesAreRefused() throws Exception {
        String rzpOrderId = "order_T" + UUID.randomUUID().toString().replace("-", "").substring(0, 13);
        when(orderClient.create(any())).thenReturn(new com.razorpay.Order(new JSONObject().put("id", rzpOrderId)),
            new com.razorpay.Order(new JSONObject().put("id", rzpOrderId + "R"))); // Razorpay issues a new id per attempt
        String owner = customer();
        String other = customer();
        String orderId = placeOrder(owner);

        ResponseEntity<String> res = intent(owner, orderId);
        assertThat(res.getStatusCode().value()).as(res.getBody()).isEqualTo(200);
        assertThat(data(res).path("razorpayOrderId").asText()).isEqualTo(rzpOrderId);
        assertThat(data(res).path("razorpayKeyId").asText()).isEqualTo("rzp_test_UnitTestKey01");
        assertThat(status(orderId)).isEqualTo(OrderStatus.PAYMENT_PENDING);
        // retry ("Pay" again on an awaiting-payment order) works and keeps the status
        ResponseEntity<String> retry = intent(owner, orderId);
        assertThat(retry.getStatusCode().value()).as(retry.getBody()).isEqualTo(200);
        assertThat(status(orderId)).isEqualTo(OrderStatus.PAYMENT_PENDING);

        String paymentId = "pay_TestPayment001";
        // forged signature: refused, order stays unpaid
        assertThat(verify(owner, rzpOrderId, paymentId, "deadbeef").getStatusCode().is2xxSuccessful()).isFalse();
        assertThat(status(orderId)).isEqualTo(OrderStatus.PAYMENT_PENDING);
        // another customer, valid signature: 404, order stays unpaid
        assertThat(verify(other, rzpOrderId, paymentId, sign(rzpOrderId, paymentId)).getStatusCode().value()).isEqualTo(404);
        assertThat(status(orderId)).isEqualTo(OrderStatus.PAYMENT_PENDING);
        // owner, signature computed the way Razorpay Checkout does: paid
        ResponseEntity<String> ok = verify(owner, rzpOrderId, paymentId, sign(rzpOrderId, paymentId));
        assertThat(ok.getStatusCode().value()).as(ok.getBody()).isEqualTo(200);
        assertThat(data(ok).asBoolean()).isTrue();
        assertThat(status(orderId)).isEqualTo(OrderStatus.PAID);
        assertThat(intents.findByRazorpayOrderId(rzpOrderId).orElseThrow().getStatus()).isEqualTo(PaymentStatus.CAPTURED);
    }

    @Test
    void leftoverMockOrderCannotBePaidOnceKeysAreConfigured() {
        String owner = customer();
        String orderId = placeOrder(owner);
        String mockId = "order_mock_" + UUID.randomUUID().toString().replace("-", "").substring(0, 14);
        intents.save(PaymentIntent.builder().orderId(UUID.fromString(orderId)).amountPaisa(1000L).currency("INR")
            .status(PaymentStatus.CREATED).razorpayOrderId(mockId).idempotencyKey(UUID.randomUUID()).build());

        assertThat(verify(owner, mockId, "pay_Anything", "anything").getStatusCode().is2xxSuccessful()).isFalse();
        assertThat(status(orderId)).isNotEqualTo(OrderStatus.PAID);
    }

    // ─── helpers ─────────────────────────────────────────────────────────
    private ResponseEntity<String> intent(String token, String orderId) {
        return call(HttpMethod.POST, "/api/v1/payments/intent", Map.of("orderId", orderId, "idempotencyKey", UUID.randomUUID()), token);
    }

    private ResponseEntity<String> verify(String token, String rzpOrderId, String paymentId, String signature) {
        return call(HttpMethod.POST, "/api/v1/payments/verify",
            Map.of("razorpayOrderId", rzpOrderId, "razorpayPaymentId", paymentId, "razorpaySignature", signature), token);
    }

    private OrderStatus status(String orderId) {
        return orders.findById(UUID.fromString(orderId)).orElseThrow().getStatus();
    }

    private static String sign(String orderId, String paymentId) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal((orderId + "|" + paymentId).getBytes(StandardCharsets.UTF_8)));
    }

    private String customer() {
        String phone = nextPhone();
        ResponseEntity<String> res = call(HttpMethod.POST, "/api/v1/auth/register",
            Map.of("phone", phone, "email", "pay" + phone + "@test.local", "name", "Pay Test", "userType", "CUSTOMER", "password", PW), null);
        assertThat(res.getStatusCode().value()).as(res.getBody()).isEqualTo(200);
        return data(res).path("accessToken").asText();
    }

    /** A fresh approved seller listing (5 units), one unit in the customer's cart, and an order for it. */
    private String placeOrder(String customerToken) {
        String phone = nextPhone();
        ResponseEntity<String> reg = call(HttpMethod.POST, "/api/v1/sellers/register-business",
            Map.of("companyName", "Pay Seller " + phone, "email", "pseller" + phone + "@test.local", "phone", phone, "password", PW), null);
        assertThat(reg.getStatusCode().value()).as(reg.getBody()).isEqualTo(201);
        UUID sellerId = UUID.fromString(data(reg).path("seller").path("id").asText());
        sellers.findById(sellerId).ifPresent(s -> { s.setStatus(SellerStatus.VERIFIED); sellers.save(s); });
        String seller = data(reg).path("accessToken").asText();

        String sku = "PAY-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        ResponseEntity<String> p = call(HttpMethod.POST, "/api/v1/products", Map.of("title", "Robot " + sku, "categoryId", categoryId,
            "variants", new Object[]{Map.of("sku", sku, "variantAttributes", "{\"color\":\"Olive\"}")}), seller);
        assertThat(p.getStatusCode().value()).as(p.getBody()).isEqualTo(200);
        UUID productId = UUID.fromString(data(p).path("id").asText());
        UUID variantId = UUID.fromString(data(call(HttpMethod.GET, "/api/v1/products/mine/" + productId, null, seller))
            .path("variants").get(0).path("id").asText());
        ResponseEntity<String> l = call(HttpMethod.POST, "/api/v1/listings", Map.of("variantId", variantId, "mrpPaisa", 50000, "sellingPricePaisa", 45000), seller);
        assertThat(l.getStatusCode().value()).as(l.getBody()).isEqualTo(200);
        assertThat(call(HttpMethod.POST, "/api/v1/inventory/adjust",
            Map.of("variantId", variantId, "qtyChange", 5, "eventType", "STOCK_IN", "reason", "Opening stock"), seller).getStatusCode().value()).isEqualTo(200);
        jdbc.update("UPDATE catalog_schema.products SET status = 'APPROVED' WHERE id = ?", productId);

        ResponseEntity<String> cart = call(HttpMethod.POST, "/api/v1/cart/items",
            Map.of("variantId", variantId, "sellerListingId", data(l).path("id").asText(), "qty", 1), customerToken);
        assertThat(cart.getStatusCode().value()).as(cart.getBody()).isEqualTo(200);
        ResponseEntity<String> addr = call(HttpMethod.POST, "/api/v1/users/me/addresses",
            Map.of("label", "Home", "line1", "12 MG Road", "city", "Pune", "state", "Maharashtra", "pincode", "411001", "isDefault", true), customerToken);
        assertThat(addr.getStatusCode().value()).as(addr.getBody()).isEqualTo(200);
        ResponseEntity<String> order = call(HttpMethod.POST, "/api/v1/orders",
            Map.of("addressId", data(addr).path("id").asText(), "idempotencyKey", UUID.randomUUID()), customerToken);
        assertThat(order.getStatusCode().value()).as(order.getBody()).isEqualTo(200);
        return data(order).path("id").asText();
    }

    private static String nextPhone() {
        return String.valueOf(6000000000L + PHONE.incrementAndGet());
    }

    private ResponseEntity<String> call(HttpMethod method, String path, Object body, String token) {
        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_JSON);
        if (token != null) h.setBearerAuth(token);
        return http.exchange(path, method, new HttpEntity<>(body, h), String.class);
    }

    private JsonNode data(ResponseEntity<String> res) {
        try {
            return json.readTree(res.getBody()).path("data");
        } catch (Exception e) {
            throw new AssertionError("Bad JSON: " + res.getBody(), e);
        }
    }
}
