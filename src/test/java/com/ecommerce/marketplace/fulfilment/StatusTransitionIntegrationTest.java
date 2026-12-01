package com.ecommerce.marketplace.fulfilment;

import com.ecommerce.marketplace.catalog.model.Category;
import com.ecommerce.marketplace.catalog.repository.CategoryRepository;
import com.ecommerce.marketplace.delivery.model.ShipmentStatus;
import com.ecommerce.marketplace.delivery.repository.ShipmentRepository;
import com.ecommerce.marketplace.order.model.Order;
import com.ecommerce.marketplace.order.model.OrderItem;
import com.ecommerce.marketplace.order.model.OrderItemStatus;
import com.ecommerce.marketplace.order.model.OrderStatus;
import com.ecommerce.marketplace.order.repository.OrderItemRepository;
import com.ecommerce.marketplace.order.repository.OrderRepository;
import com.ecommerce.marketplace.payment.model.PaymentIntent;
import com.ecommerce.marketplace.payment.model.PaymentStatus;
import com.ecommerce.marketplace.payment.repository.PaymentIntentRepository;
import com.ecommerce.marketplace.seller.model.SellerStatus;
import com.ecommerce.marketplace.seller.repository.SellerRepository;
import com.ecommerce.marketplace.testsupport.IntegrationTestBase;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Role-based status control (StatusTransitionPolicy): allowed paths pass and keep order/item/shipment in sync with a
 * history row per change; wrong role, skipped step, other owner, admin without reason and stale versions fail.
 * Postgres + Redis via Testcontainers, never the live database.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class StatusTransitionIntegrationTest extends IntegrationTestBase {

    private static final AtomicInteger PHONE = new AtomicInteger(830000000);
    private static final String PW = "Secret@123";

    @Autowired TestRestTemplate http;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired CategoryRepository categories;
    @Autowired SellerRepository sellers;
    @Autowired OrderRepository orders;
    @Autowired OrderItemRepository orderItems;
    @Autowired ShipmentRepository shipments;
    @Autowired PaymentIntentRepository intents;

    record User(String token, UUID id) {}
    record Fixture(UUID itemId, UUID orderId, User customer) {}

    UUID categoryId;
    User sellerA, sellerB, admin;
    UUID sellerAId;

    @BeforeAll
    void setUp() {
        categoryId = categories.save(Category.builder().name("Flow Cat").slug("flow-cat-" + UUID.randomUUID()).build()).getId();
        String[] a = seller("Flow Alpha");
        sellerA = new User(a[0], null);
        sellerAId = UUID.fromString(a[1]);
        sellerB = new User(seller("Flow Beta")[0], null);
        admin = withRole("ROLE_ADMIN");
    }

    /** A fresh user given {@code role}, signed in again so the token carries it. */
    private User withRole(String role) {
        User base = customer();
        String email = jdbc.queryForObject("SELECT email FROM identity_schema.users WHERE id = ?", String.class, base.id());
        jdbc.update("INSERT INTO identity_schema.user_roles (user_id, role) VALUES (?, ?)", base.id(), role);
        ResponseEntity<String> login = call(HttpMethod.POST, "/api/v1/auth/login", Map.of("identifier", email, "password", PW), null);
        assertThat(login.getStatusCode().value()).as(login.getBody()).isEqualTo(200);
        return new User(data(login).path("accessToken").asText(), base.id());
    }

    @Test
    void supportWorksForSellerAndAdmin() {
        ResponseEntity<String> created = call(HttpMethod.POST, "/api/v1/support/tickets",
            Map.of("category", "ACCOUNT_ISSUE", "subject", "Payout question", "description", "When is my payout?"), sellerA.token());
        assertThat(created.getStatusCode().value()).as(created.getBody()).isEqualTo(200);
        String id = data(created).path("id").asText();
        for (var r : List.of(
                call(HttpMethod.GET, "/api/v1/support/tickets/me?page=0&size=10&sort=createdAt,desc", null, sellerA.token()),
                call(HttpMethod.GET, "/api/v1/support/tickets/" + id, null, sellerA.token()),
                call(HttpMethod.POST, "/api/v1/support/tickets/" + id + "/messages", Map.of("message", "Any update?"), sellerA.token()),
                call(HttpMethod.GET, "/api/v1/support/tickets?page=0&size=20", null, admin.token()),
                call(HttpMethod.GET, "/api/v1/support/tickets?page=0&size=20&status=OPEN", null, admin.token()),
                call(HttpMethod.GET, "/api/v1/support/tickets/" + id, null, admin.token()),
                call(HttpMethod.POST, "/api/v1/support/tickets/" + id + "/messages", Map.of("message", "Checking", "isInternalNote", true), admin.token()),
                call(HttpMethod.PATCH, "/api/v1/support/tickets/" + id + "/assign", Map.of("agentId", admin.id()), admin.token()),
                call(HttpMethod.PATCH, "/api/v1/support/tickets/" + id + "/status", Map.of("status", "RESOLVED"), admin.token()))) {
            assertThat(r.getStatusCode().value()).as(r.getBody()).isEqualTo(200);
        }
    }

    @Test
    void deliveryPartnerNeedsTheAssignmentAndTheOtp() {
        Fixture f = paidItem();
        String t = "/api/v1/fulfilment/items/" + f.itemId() + "/transitions";
        step(t, sellerA, Map.of("to", "PACKED"));
        step(t, sellerA, Map.of("to", "SHIPPED", "carrierName", "Robo Fleet", "trackingNumber", "RF-1"));
        UUID shipmentId = shipments.findByOrderId(f.orderId()).get(0).getId();
        User partner = withRole("ROLE_DELIVERY_PARTNER");
        User other = withRole("ROLE_DELIVERY_PARTNER");
        jdbc.update("UPDATE shipping_schema.shipments SET delivery_partner_id = ? WHERE id = ?", partner.id(), shipmentId);
        String d = "/api/v1/delivery/shipments/" + shipmentId;

        assertThat(call(HttpMethod.POST, d + "/out-for-delivery", null, other.token()).getStatusCode().is2xxSuccessful()).isFalse();
        assertThat(call(HttpMethod.POST, d + "/out-for-delivery", null, partner.token()).getStatusCode().value()).isEqualTo(200);
        ResponseEntity<String> wrong = call(HttpMethod.POST, d + "/deliver", Map.of("otp", "0000"), partner.token());
        assertThat(wrong.getStatusCode().value()).isEqualTo(409);
        assertThat(wrong.getBody()).contains("INVALID_DELIVERY_OTP");
        assertThat(jdbc.queryForObject("SELECT otp_attempts FROM shipping_schema.shipments WHERE id = ?", Integer.class, shipmentId)).isEqualTo(1);
        String otp = jdbc.queryForObject("SELECT delivery_otp FROM shipping_schema.shipments WHERE id = ?", String.class, shipmentId);
        assertThat(call(HttpMethod.POST, d + "/deliver", Map.of("otp", otp), partner.token()).getStatusCode().value()).isEqualTo(200);
        assertThat(orders.findById(f.orderId()).orElseThrow().getStatus()).isEqualTo(OrderStatus.DELIVERED);
        assertThat(orderItems.findById(f.itemId()).orElseThrow().getStatus()).isEqualTo(OrderItemStatus.DELIVERED);
        JsonNode history = data(call(HttpMethod.GET, "/api/v1/fulfilment/orders/" + f.orderId() + "/history", null, admin.token()));
        assertThat(history.toString()).contains("DELIVERY_PARTNER");
    }

    @Test
    void sellerPathMovesItemShipmentAndOrderTogetherAndRecordsHistory() {
        Fixture f = paidItem();
        String t = "/api/v1/fulfilment/items/" + f.itemId() + "/transitions";

        JsonNode view = data(call(HttpMethod.GET, t, null, sellerA.token()));
        assertThat(view.path("status").asText()).isEqualTo("PLACED");
        assertThat(view.path("actorRole").asText()).isEqualTo("SELLER");
        assertThat(view.path("transitions").toString()).contains("PACKED", "CANCELLED").doesNotContain("SHIPPED");

        assertThat(step(t, sellerA, Map.of("to", "PACKED")).path("status").asText()).isEqualTo("PACKED");
        ResponseEntity<String> noTracking = call(HttpMethod.POST, t, Map.of("to", "SHIPPED"), sellerA.token());
        assertThat(noTracking.getStatusCode().value()).isEqualTo(400);
        assertThat(noTracking.getBody()).contains("COURIER_REQUIRED");
        assertThat(step(t, sellerA, Map.of("to", "SHIPPED", "carrierName", "Delhivery", "trackingNumber", "DLV-777")).path("status").asText())
            .isEqualTo("SHIPPED");
        assertThat(orders.findById(f.orderId()).orElseThrow().getStatus()).isEqualTo(OrderStatus.SHIPPED);
        assertThat(shipments.findByOrderId(f.orderId())).singleElement().satisfies(s -> assertThat(s.getStatus()).isEqualTo(ShipmentStatus.PICKED_UP));

        // customer can no longer cancel
        ResponseEntity<String> lateCancel = call(HttpMethod.POST, "/api/v1/orders/" + f.orderId() + "/cancel", null, f.customer().token());
        assertThat(lateCancel.getStatusCode().value()).isEqualTo(409);
        assertThat(lateCancel.getBody()).contains("ALREADY_SHIPPED");

        step(t, sellerA, Map.of("to", "IN_TRANSIT"));
        step(t, sellerA, Map.of("to", "OUT_FOR_DELIVERY"));
        assertThat(step(t, sellerA, Map.of("to", "DELIVERED")).path("status").asText()).isEqualTo("DELIVERED");
        assertThat(orderItems.findById(f.itemId()).orElseThrow().getStatus()).isEqualTo(OrderItemStatus.DELIVERED);
        assertThat(orders.findById(f.orderId()).orElseThrow().getStatus()).isEqualTo(OrderStatus.DELIVERED);
        assertThat(shipments.findByOrderId(f.orderId()).get(0).getStatus()).isEqualTo(ShipmentStatus.DELIVERED);

        // DELIVERED is final
        ResponseEntity<String> after = call(HttpMethod.POST, t, Map.of("to", "FAILED", "reason", "Too late"), sellerA.token());
        assertThat(after.getStatusCode().value()).isEqualTo(409);
        assertThat(after.getBody()).contains("STATUS_FINAL");

        // full history for the admin, a reason-free timeline for the customer
        JsonNode full = data(call(HttpMethod.GET, "/api/v1/fulfilment/orders/" + f.orderId() + "/history", null, admin.token()));
        assertThat(full.toString()).contains("\"PACKED\"", "\"SHIPPED\"", "\"IN_TRANSIT\"", "\"OUT_FOR_DELIVERY\"", "\"DELIVERED\"", "SELLER", "DLV-777");
        JsonNode timeline = data(call(HttpMethod.GET, "/api/v1/fulfilment/orders/" + f.orderId() + "/history", null, f.customer().token()));
        assertThat(timeline.size()).isPositive();
        for (JsonNode e : timeline) {
            assertThat(e.hasNonNull("reason")).isFalse();
            assertThat(e.hasNonNull("actorRole")).isFalse();
            assertThat(e.hasNonNull("actorName")).isFalse();
        }
        assertThat(timeline.toString()).contains("\"DELIVERED\"", "DLV-777");
        // the customer was notified
        JsonNode notes = data(call(HttpMethod.GET, "/api/v1/notifications/me", null, f.customer().token()));
        assertThat(notes.toString()).contains("shipped", "delivered");
    }

    @Test
    void wrongRoleSkippedStepOtherOwnerStaleVersionAndMissingReasonsFail() {
        Fixture f = paidItem();
        String t = "/api/v1/fulfilment/items/" + f.itemId() + "/transitions";

        // other owner: 404, before and after
        assertThat(call(HttpMethod.GET, t, null, sellerB.token()).getStatusCode().value()).isEqualTo(404);
        assertThat(call(HttpMethod.POST, t, Map.of("to", "PACKED"), sellerB.token()).getStatusCode().value()).isEqualTo(404);
        // wrong role: the customer can't pack
        ResponseEntity<String> customerPack = call(HttpMethod.POST, t, Map.of("to", "PACKED"), f.customer().token());
        assertThat(customerPack.getStatusCode().value()).isEqualTo(403);
        assertThat(customerPack.getBody()).contains("TRANSITION_NOT_ALLOWED_FOR_ROLE");
        // skipped step: ship before packing
        ResponseEntity<String> skip = call(HttpMethod.POST, t, Map.of("to", "SHIPPED", "carrierName", "Blue Dart", "trackingNumber", "BD1"), sellerA.token());
        assertThat(skip.getStatusCode().value()).isEqualTo(409);
        assertThat(skip.getBody()).contains("INVALID_TRANSITION");
        // stale version
        long v = data(call(HttpMethod.GET, t, null, sellerA.token())).path("version").asLong();
        ResponseEntity<String> stale = call(HttpMethod.POST, t, Map.of("to", "PACKED", "version", v + 5), sellerA.token());
        assertThat(stale.getStatusCode().value()).isEqualTo(409);
        assertThat(stale.getBody()).contains("CONCURRENT_UPDATE");
        // admin without a reason
        ResponseEntity<String> adminNoReason = call(HttpMethod.POST, t, Map.of("to", "PACKED"), admin.token());
        assertThat(adminNoReason.getStatusCode().value()).isEqualTo(400);
        assertThat(adminNoReason.getBody()).contains("REASON_REQUIRED");

        step(t, sellerA, Map.of("to", "PACKED", "version", v));
        step(t, sellerA, Map.of("to", "SHIPPED", "carrierName", "Blue Dart", "trackingNumber", "BD1"));
        // skipped step after dispatch: in transit first
        assertThat(call(HttpMethod.POST, t, Map.of("to", "OUT_FOR_DELIVERY"), sellerA.token()).getStatusCode().value()).isEqualTo(409);
        step(t, sellerA, Map.of("to", "IN_TRANSIT"));
        // FAILED needs a reason; FAILED → RETURNED
        ResponseEntity<String> failNoReason = call(HttpMethod.POST, t, Map.of("to", "FAILED"), sellerA.token());
        assertThat(failNoReason.getStatusCode().value()).isEqualTo(400);
        assertThat(failNoReason.getBody()).contains("REASON_REQUIRED");
        assertThat(step(t, sellerA, Map.of("to", "FAILED", "reason", "Address locked")).path("transitions").toString())
            .contains("OUT_FOR_DELIVERY", "RETURNED");
        assertThat(step(t, sellerA, Map.of("to", "RETURNED", "reason", "Customer unreachable")).path("status").asText()).isEqualTo("RETURNED");
        assertThat(orderItems.findById(f.itemId()).orElseThrow().getStatus()).isEqualTo(OrderItemStatus.RETURNED);
    }

    @Test
    void adminOverrideNeedsAReasonCascadesAndIsAudited() {
        Fixture f = paidItem();
        String path = "/api/v1/orders/" + f.orderId() + "/status";
        ResponseEntity<String> noReason = call(HttpMethod.PATCH, path, Map.of("status", "PROCESSING"), admin.token());
        assertThat(noReason.getStatusCode().value()).isEqualTo(400);
        assertThat(noReason.getBody()).contains("REASON_REQUIRED");
        assertThat(call(HttpMethod.PATCH, path, Map.of("status", "PROCESSING", "reason", "Seller confirmed by phone"), sellerA.token())
            .getStatusCode().value()).isEqualTo(403);

        // the order state machine still applies: PAID can't jump straight to SHIPPED
        assertThat(call(HttpMethod.PATCH, path, Map.of("status", "SHIPPED", "reason", "Skipping ahead"), admin.token()).getStatusCode().value()).isEqualTo(409);
        assertThat(data(call(HttpMethod.PATCH, path, Map.of("status", "PROCESSING", "reason", "Seller confirmed packing by phone"), admin.token()))
            .path("status").asText()).isEqualTo("PROCESSING");
        assertThat(orderItems.findById(f.itemId()).orElseThrow().getStatus()).isEqualTo(OrderItemStatus.PROCESSING);
        assertThat(data(call(HttpMethod.PATCH, path, Map.of("status", "SHIPPED", "reason", "Courier pickup confirmed offline"), admin.token()))
            .path("status").asText()).isEqualTo("SHIPPED");
        assertThat(orderItems.findById(f.itemId()).orElseThrow().getStatus()).isEqualTo(OrderItemStatus.SHIPPED);
        assertThat(data(call(HttpMethod.PATCH, path, Map.of("status", "DELIVERED", "reason", "POD received from courier"), admin.token()))
            .path("status").asText()).isEqualTo("DELIVERED");
        assertThat(orderItems.findById(f.itemId()).orElseThrow().getStatus()).isEqualTo(OrderItemStatus.DELIVERED);
        assertThat(shipments.findByOrderId(f.orderId())).allSatisfy(s -> assertThat(s.getStatus()).isEqualTo(ShipmentStatus.DELIVERED));

        JsonNode full = data(call(HttpMethod.GET, "/api/v1/fulfilment/orders/" + f.orderId() + "/history", null, admin.token()));
        assertThat(full.toString()).contains("POD received from courier", "ADMIN", "Customer Test");
        // the seller sees their item's history without admin names
        JsonNode sellerView = data(call(HttpMethod.GET, "/api/v1/fulfilment/items/" + f.itemId() + "/history", null, sellerA.token()));
        assertThat(sellerView.toString()).contains("DELIVERED").doesNotContain("Customer Test");
        assertThat(call(HttpMethod.GET, "/api/v1/fulfilment/orders/" + f.orderId() + "/history", null, sellerB.token()).getStatusCode().value()).isEqualTo(404);
    }

    @Test
    void customerCancelsAPaidOrderBeforeShippingAndGetsRefunded() {
        Fixture f = paidItem();
        intents.save(PaymentIntent.builder().orderId(f.orderId()).amountPaisa(50000L).currency("INR").status(PaymentStatus.CAPTURED)
            .razorpayOrderId("order_mock_" + UUID.randomUUID().toString().replace("-", "").substring(0, 14))
            .razorpayPaymentId("pay_Test" + UUID.randomUUID().toString().substring(0, 8)).idempotencyKey(UUID.randomUUID()).build());
        step("/api/v1/fulfilment/items/" + f.itemId() + "/transitions", sellerA, Map.of("to", "PACKED"));

        JsonNode cancelled = data(call(HttpMethod.POST, "/api/v1/orders/" + f.orderId() + "/cancel", null, f.customer().token()));
        assertThat(cancelled.path("status").asText()).isEqualTo("CANCELLED");
        assertThat(orderItems.findById(f.itemId()).orElseThrow().getStatus()).isEqualTo(OrderItemStatus.CANCELLED);
        assertThat(intents.findByOrderId(f.orderId())).singleElement().satisfies(i -> assertThat(i.getStatus()).isEqualTo(PaymentStatus.REFUNDED));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM payment_schema.refunds WHERE order_id = ?", Integer.class, f.orderId())).isEqualTo(1);
        // the seller is told in the history and the customer timeline shows the cancellation
        assertThat(data(call(HttpMethod.GET, "/api/v1/fulfilment/orders/" + f.orderId() + "/history", null, f.customer().token())).toString())
            .contains("\"CANCELLED\"");
    }

    // ─── helpers ─────────────────────────────────────────────────────────
    private JsonNode step(String path, User who, Map<String, Object> body) {
        ResponseEntity<String> res = call(HttpMethod.POST, path, new HashMap<>(body), who.token());
        assertThat(res.getStatusCode().value()).as(res.getBody()).isEqualTo(200);
        return data(res);
    }

    /** A PAID order of a fresh customer with one seller-fulfilled item of seller A. */
    private Fixture paidItem() {
        String sku = "FLOW-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        ResponseEntity<String> p = call(HttpMethod.POST, "/api/v1/products", Map.of("title", "Robot " + sku, "categoryId", categoryId,
            "variants", new Object[]{Map.of("sku", sku, "variantAttributes", "{\"color\":\"Olive\"}")}), sellerA.token());
        assertThat(p.getStatusCode().value()).as(p.getBody()).isEqualTo(200);
        UUID productId = UUID.fromString(data(p).path("id").asText());
        UUID variantId = UUID.fromString(data(call(HttpMethod.GET, "/api/v1/products/mine/" + productId, null, sellerA.token()))
            .path("variants").get(0).path("id").asText());
        ResponseEntity<String> l = call(HttpMethod.POST, "/api/v1/listings", Map.of("variantId", variantId, "mrpPaisa", 50000, "sellingPricePaisa", 50000), sellerA.token());
        assertThat(l.getStatusCode().value()).as(l.getBody()).isEqualTo(200);

        User customer = customer();
        Order order = new Order();
        order.setOrderNumber("ORD-" + UUID.randomUUID().toString().substring(0, 8));
        order.setCustomerId(customer.id());
        order.setStatus(OrderStatus.PAID);
        order.setShippingAddressSnapshot("{\"recipientName\":\"Asha\",\"city\":\"Pune\",\"pincode\":\"411001\"}");
        order.setSubtotalPaisa(50000L);
        order.setTaxPaisa(0L);
        order.setShippingPaisa(0L);
        order.setTotalPaisa(50000L);
        order.setIdempotencyKey(UUID.randomUUID());
        order = orders.save(order);
        OrderItem item = new OrderItem();
        item.setOrder(order);
        item.setVariantId(variantId);
        item.setSellerId(sellerAId);
        item.setSellerListingId(UUID.fromString(data(l).path("id").asText()));
        item.setProductSnapshot("{\"title\":\"Robot\",\"sku\":\"" + sku + "\"}");
        item.setQty(1);
        item.setUnitPricePaisa(50000L);
        item.setMrpPaisa(50000L);
        item.setTaxPaisa(0L);
        item.setTotalPaisa(50000L);
        item.setStatus(OrderItemStatus.CREATED);
        item = orderItems.save(item);
        return new Fixture(item.getId(), order.getId(), customer);
    }

    private String[] seller(String company) {
        String phone = nextPhone();
        ResponseEntity<String> reg = call(HttpMethod.POST, "/api/v1/sellers/register-business",
            Map.of("companyName", company + " " + phone, "email", "flow" + phone + "@test.local", "phone", phone, "password", PW), null);
        assertThat(reg.getStatusCode().value()).as(reg.getBody()).isEqualTo(201);
        UUID sellerId = UUID.fromString(data(reg).path("seller").path("id").asText());
        sellers.findById(sellerId).ifPresent(s -> { s.setStatus(SellerStatus.VERIFIED); sellers.save(s); });
        return new String[]{data(reg).path("accessToken").asText(), sellerId.toString()};
    }

    private User customer() {
        String phone = nextPhone();
        ResponseEntity<String> res = call(HttpMethod.POST, "/api/v1/auth/register",
            Map.of("phone", phone, "email", "fc" + phone + "@test.local", "name", "Customer Test", "userType", "CUSTOMER", "password", PW), null);
        assertThat(res.getStatusCode().value()).as(res.getBody()).isEqualTo(200);
        return new User(data(res).path("accessToken").asText(), UUID.fromString(data(res).path("user").path("id").asText()));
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
