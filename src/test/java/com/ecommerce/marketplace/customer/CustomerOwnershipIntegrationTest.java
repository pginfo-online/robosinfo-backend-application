package com.ecommerce.marketplace.customer;

import com.ecommerce.marketplace.catalog.model.Category;
import com.ecommerce.marketplace.catalog.repository.CategoryRepository;
import com.ecommerce.marketplace.order.model.OrderStatus;
import com.ecommerce.marketplace.order.repository.OrderRepository;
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
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Customer website: one ownership/scoping check per module. A customer only ever reaches their own cart, orders,
 * payments, returns, reviews and addresses (404 otherwise); drafts stay hidden; totals are computed on the server.
 * Postgres + Redis via Testcontainers, never the live database.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class CustomerOwnershipIntegrationTest extends IntegrationTestBase {

    private static final AtomicInteger PHONE = new AtomicInteger(800000000);
    private static final String PW = "Secret@123";

    @Autowired TestRestTemplate http;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired CategoryRepository categories;
    @Autowired SellerRepository sellers;
    @Autowired OrderRepository orders;

    record Customer(String token, UUID id, String refreshToken, String email) {}
    record Item(String sellerToken, UUID productId, String slug, UUID variantId, UUID listingId, String sku) {}

    UUID categoryId;

    @BeforeAll
    void setUp() {
        categoryId = categories.save(Category.builder().name("Store Cat").slug("store-cat-" + UUID.randomUUID()).build()).getId();
    }

    // ─── 1. Auth ─────────────────────────────────────────────────────────
    @Test
    void authSessionIsTheCallerOnlyAndPasswordChangeRevokesSessions() {
        Customer a = customer();
        Customer b = customer();
        // login with email via the shared identifier field
        ResponseEntity<String> login = call(HttpMethod.POST, "/api/v1/auth/login", Map.of("identifier", a.email(), "password", PW), null);
        assertThat(login.getStatusCode().value()).as(login.getBody()).isEqualTo(200);
        assertThat(data(call(HttpMethod.GET, "/api/v1/users/me", null, a.token())).path("id").asText()).isEqualTo(a.id().toString());
        assertThat(data(call(HttpMethod.GET, "/api/v1/users/me", null, b.token())).path("id").asText()).isEqualTo(b.id().toString());

        assertThat(data(call(HttpMethod.GET, "/api/v1/users/me/password", null, a.token())).path("hasPassword").asBoolean()).isTrue();
        ResponseEntity<String> wrong = call(HttpMethod.POST, "/api/v1/users/me/password", Map.of("currentPassword", "nope", "newPassword", "Better@456"), a.token());
        assertThat(wrong.getStatusCode().value()).isEqualTo(409);
        assertThat(wrong.getBody()).contains("INVALID_CURRENT_PASSWORD");
        assertThat(call(HttpMethod.POST, "/api/v1/users/me/password", Map.of("currentPassword", PW, "newPassword", "Better@456"), a.token())
            .getStatusCode().value()).isEqualTo(200);
        // all of A's sessions are revoked; B is untouched
        assertThat(call(HttpMethod.POST, "/api/v1/auth/refresh", Map.of("refreshToken", a.refreshToken()), null).getStatusCode().value()).isEqualTo(401);
        assertThat(call(HttpMethod.POST, "/api/v1/auth/refresh", Map.of("refreshToken", b.refreshToken()), null).getStatusCode().value()).isEqualTo(200);
    }

    // ─── 2. Home ─────────────────────────────────────────────────────────
    @Test
    void homeDataIsPublicAndDraftsStayHidden() {
        assertThat(call(HttpMethod.GET, "/api/v1/promotions/banners", null, null).getStatusCode().value()).isEqualTo(200);
        assertThat(call(HttpMethod.GET, "/api/v1/categories", null, null).getStatusCode().value()).isEqualTo(200);
        Item draft = item(5, false);
        JsonNode featured = data(call(HttpMethod.GET, "/api/v1/products/featured?limit=50", null, null));
        featured.forEach(p -> assertThat(p.path("id").asText()).isNotEqualTo(draft.productId().toString()));
        // a draft is 404 to the public and to other users, visible to its creator
        assertThat(call(HttpMethod.GET, "/api/v1/products/slug/" + draft.slug(), null, null).getStatusCode().value()).isEqualTo(404);
        assertThat(call(HttpMethod.GET, "/api/v1/products/" + draft.productId(), null, customer().token()).getStatusCode().value()).isEqualTo(404);
        assertThat(call(HttpMethod.GET, "/api/v1/products/" + draft.productId(), null, draft.sellerToken()).getStatusCode().value()).isEqualTo(200);
    }

    // ─── 3. Catalog ──────────────────────────────────────────────────────
    @Test
    void searchListsApprovedProductsOnly() {
        Item draft = item(5, false);
        Item live = item(5, true);
        JsonNode hidden = data(call(HttpMethod.GET, "/api/v1/search?q=" + draft.sku(), null, null));
        hidden.path("products").forEach(p -> assertThat(p.path("id").asText()).isNotEqualTo(draft.productId().toString()));
        JsonNode found = data(call(HttpMethod.GET, "/api/v1/search?q=" + live.sku() + "&sortBy=PRICE_LOW_HIGH&minPrice=40000&maxPrice=50000", null, null));
        assertThat(found.path("products").findValuesAsText("id")).contains(live.productId().toString());
        JsonNode outOfRange = data(call(HttpMethod.GET, "/api/v1/search?q=" + live.sku() + "&maxPrice=1000", null, null));
        assertThat(outOfRange.path("products").findValuesAsText("id")).doesNotContain(live.productId().toString());
    }

    // ─── 4. Product page ─────────────────────────────────────────────────
    @Test
    void productPageShowsSellerAndLiveStock() {
        Item live = item(3, true);
        JsonNode p = data(call(HttpMethod.GET, "/api/v1/products/slug/" + live.slug(), null, null));
        JsonNode buyBox = p.path("variants").get(0).path("buyBoxListing");
        assertThat(buyBox.path("id").asText()).isEqualTo(live.listingId().toString());
        assertThat(buyBox.path("sellerName").asText()).startsWith("Store Seller");
        assertThat(buyBox.path("availableQty").asInt()).isEqualTo(3);
        assertThat(buyBox.path("inStock").asBoolean()).isTrue();
        assertThat(buyBox.path("sellingPricePaisa").asLong()).isEqualTo(45000L);
    }

    // ─── 5. Cart + wishlist ──────────────────────────────────────────────
    @Test
    void cartIsPrivateAndRechecksStock() {
        Item live = item(2, true);
        Item draft = item(5, false);
        Customer a = customer();
        Customer b = customer();
        JsonNode cart = data(addToCart(a, live, 1));
        String itemId = cart.path("items").get(0).path("id").asText();
        // B cannot touch A's cart line
        assertThat(call(HttpMethod.PUT, "/api/v1/cart/items/" + itemId, Map.of("qty", 2), b.token()).getStatusCode().value()).isEqualTo(404);
        assertThat(data(call(HttpMethod.GET, "/api/v1/cart", null, b.token())).path("items").size()).isZero();
        // stock and catalog are re-checked by the server
        ResponseEntity<String> tooMany = call(HttpMethod.PUT, "/api/v1/cart/items/" + itemId, Map.of("qty", 3), a.token());
        assertThat(tooMany.getStatusCode().value()).isEqualTo(409);
        assertThat(tooMany.getBody()).contains("INSUFFICIENT_STOCK");
        assertThat(addToCart(a, draft, 1).getStatusCode().value()).isEqualTo(404);
        Map<String, Object> mismatch = Map.of("variantId", draft.variantId(), "sellerListingId", live.listingId(), "qty", 1);
        assertThat(call(HttpMethod.POST, "/api/v1/cart/items", mismatch, a.token()).getStatusCode().value()).isEqualTo(404);
        // wishlist is per customer
        assertThat(call(HttpMethod.POST, "/api/v1/wishlist/" + live.productId(), null, a.token()).getStatusCode().is2xxSuccessful()).isTrue();
        assertThat(data(call(HttpMethod.GET, "/api/v1/wishlist/ids", null, a.token())).toString()).contains(live.productId().toString());
        assertThat(data(call(HttpMethod.GET, "/api/v1/wishlist/ids", null, b.token())).toString()).doesNotContain(live.productId().toString());
    }

    // ─── 6. Checkout ─────────────────────────────────────────────────────
    @Test
    void checkoutTotalsComeFromTheServerAndOrdersArePrivate() {
        Item live = item(5, true);
        Customer a = customer();
        Customer b = customer();
        addToCart(a, live, 2);
        JsonNode preview = data(call(HttpMethod.POST, "/api/v1/orders/preview", Map.of(), a.token()));
        assertThat(preview.path("subtotalPaisa").asLong()).isEqualTo(90000L);
        assertThat(preview.path("taxPaisa").asLong()).isEqualTo(16200L);
        assertThat(preview.path("shippingPaisa").asLong()).isZero();
        assertThat(preview.path("totalPaisa").asLong()).isEqualTo(106200L);
        assertThat(preview.path("purchasable").asBoolean()).isTrue();
        JsonNode badCoupon = data(call(HttpMethod.POST, "/api/v1/orders/preview", Map.of("couponCode", "NOPE123"), a.token()));
        assertThat(badCoupon.hasNonNull("couponCode")).as(badCoupon.toString()).isFalse();
        assertThat(badCoupon.path("couponMessage").asText()).contains("Invalid coupon");
        assertThat(badCoupon.path("totalPaisa").asLong()).isEqualTo(106200L);
        assertThat(call(HttpMethod.POST, "/api/v1/orders/preview", Map.of(), b.token()).getBody()).contains("CART_EMPTY");

        // B can't ship A's order to B's address, nor use A's address
        String aAddress = address(a);
        Map<String, Object> withA = Map.of("addressId", aAddress, "idempotencyKey", UUID.randomUUID());
        assertThat(call(HttpMethod.POST, "/api/v1/orders", withA, b.token()).getStatusCode().value()).isEqualTo(404);
        JsonNode order = data(call(HttpMethod.POST, "/api/v1/orders", withA, a.token()));
        assertThat(order.path("totalPaisa").asLong()).isEqualTo(106200L);
        String orderId = order.path("id").asText();
        Map<String, Object> intent = Map.of("orderId", orderId, "idempotencyKey", UUID.randomUUID());
        assertThat(call(HttpMethod.POST, "/api/v1/payments/intent", intent, b.token()).getStatusCode().value()).isEqualTo(404);
        assertThat(call(HttpMethod.POST, "/api/v1/payments/intent", intent, a.token()).getStatusCode().value()).isEqualTo(200);
    }

    // ─── 7. Orders + returns ─────────────────────────────────────────────
    @Test
    void ordersTrackingCancelAndReturnsAreOwnerOnly() {
        Item live = item(4, true);
        Customer a = customer();
        Customer b = customer();
        addToCart(a, live, 1);
        JsonNode order = data(call(HttpMethod.POST, "/api/v1/orders", Map.of("addressId", address(a), "idempotencyKey", UUID.randomUUID()), a.token()));
        String orderId = order.path("id").asText();
        assertThat(call(HttpMethod.GET, "/api/v1/orders/" + orderId, null, b.token()).getStatusCode().value()).isEqualTo(404);
        assertThat(call(HttpMethod.GET, "/api/v1/shipments/order/" + orderId, null, b.token()).getStatusCode().value()).isEqualTo(404);
        assertThat(call(HttpMethod.GET, "/api/v1/shipments/order/" + orderId, null, a.token()).getStatusCode().value()).isEqualTo(200);
        assertThat(data(call(HttpMethod.GET, "/api/v1/orders/me", null, b.token())).path("data").size()).isZero();
        assertThat(call(HttpMethod.POST, "/api/v1/orders/" + orderId + "/cancel", null, b.token()).getStatusCode().value()).isEqualTo(404);
        JsonNode cancelled = data(call(HttpMethod.POST, "/api/v1/orders/" + orderId + "/cancel", null, a.token()));
        assertThat(cancelled.path("status").asText()).isEqualTo("CANCELLED");
        assertThat(cancelled.path("items").get(0).path("status").asText()).isEqualTo("CANCELLED");

        // a paid order can be cancelled until it ships
        addToCart(a, live, 1);
        String paidNotShipped = data(call(HttpMethod.POST, "/api/v1/orders", Map.of("addressId", address(a), "idempotencyKey", UUID.randomUUID()), a.token())).path("id").asText();
        setOrderStatus(paidNotShipped, OrderStatus.PAID);
        JsonNode paidCancelled = data(call(HttpMethod.POST, "/api/v1/orders/" + paidNotShipped + "/cancel", null, a.token()));
        assertThat(paidCancelled.path("status").asText()).isEqualTo("CANCELLED");

        // …but not once anything has shipped
        addToCart(a, live, 1);
        String paidId = data(call(HttpMethod.POST, "/api/v1/orders", Map.of("addressId", address(a), "idempotencyKey", UUID.randomUUID()), a.token())).path("id").asText();
        setOrderStatus(paidId, OrderStatus.PAID);
        jdbc.update("UPDATE order_schema.order_items SET status = 'SHIPPED' WHERE order_id = ?::uuid", paidId);
        ResponseEntity<String> paidCancel = call(HttpMethod.POST, "/api/v1/orders/" + paidId + "/cancel", null, a.token());
        assertThat(paidCancel.getStatusCode().value()).isEqualTo(409);
        assertThat(paidCancel.getBody()).contains("ALREADY_SHIPPED");

        // returns: only the buyer can request one for their delivered item
        setOrderStatus(paidId, OrderStatus.DELIVERED);
        String itemId = data(call(HttpMethod.GET, "/api/v1/orders/" + paidId, null, a.token())).path("items").get(0).path("id").asText();
        Map<String, Object> ret = Map.of("orderId", paidId, "orderItemId", itemId, "returnType", "REFUND", "reason", "DEFECTIVE");
        assertThat(call(HttpMethod.POST, "/api/v1/returns", ret, b.token()).getStatusCode().value()).isEqualTo(404);
        JsonNode created = data(call(HttpMethod.POST, "/api/v1/returns", ret, a.token()));
        assertThat(created.path("status").asText()).isEqualTo("REQUESTED");
        assertThat(call(HttpMethod.GET, "/api/v1/returns/" + created.path("id").asText(), null, b.token()).getStatusCode().value()).isEqualTo(404);
        assertThat(data(call(HttpMethod.GET, "/api/v1/returns/me", null, b.token())).path("data").size()).isZero();
    }

    // ─── 8. Reviews ──────────────────────────────────────────────────────
    @Test
    void onlyTheBuyerReviewsADeliveredItem() {
        Item live = item(3, true);
        Customer a = customer();
        Customer b = customer();
        addToCart(a, live, 1);
        String orderId = data(call(HttpMethod.POST, "/api/v1/orders", Map.of("addressId", address(a), "idempotencyKey", UUID.randomUUID()), a.token())).path("id").asText();
        String itemId = data(call(HttpMethod.GET, "/api/v1/orders/" + orderId, null, a.token())).path("items").get(0).path("id").asText();
        Map<String, Object> review = Map.of("orderId", orderId, "orderItemId", itemId, "rating", 5, "title", "Great");
        ResponseEntity<String> early = call(HttpMethod.POST, "/api/v1/reviews", review, a.token());
        assertThat(early.getStatusCode().value()).isEqualTo(409);
        assertThat(early.getBody()).contains("ORDER_NOT_DELIVERED");
        setOrderStatus(orderId, OrderStatus.DELIVERED);
        assertThat(call(HttpMethod.POST, "/api/v1/reviews", review, b.token()).getStatusCode().value()).isEqualTo(404);
        assertThat(call(HttpMethod.POST, "/api/v1/reviews", review, a.token()).getStatusCode().value()).isEqualTo(200);
        assertThat(call(HttpMethod.POST, "/api/v1/reviews", review, a.token()).getBody()).contains("DUPLICATE_REVIEW");
        Map<String, Object> tooLong = new HashMap<>(review);
        tooLong.put("title", "x".repeat(101));
        assertThat(call(HttpMethod.POST, "/api/v1/reviews", tooLong, a.token()).getStatusCode().value()).isEqualTo(400);
    }

    // ─── 9. Account ──────────────────────────────────────────────────────
    @Test
    void addressesAndNotificationsAreOwnerOnly() {
        Customer a = customer();
        Customer b = customer();
        String aAddress = address(a);
        Map<String, Object> edit = Map.of("line1", "Hijacked 1", "city", "Pune", "state", "Maharashtra", "pincode", "411002");
        assertThat(call(HttpMethod.PUT, "/api/v1/users/me/addresses/" + aAddress, edit, b.token()).getStatusCode().value()).isEqualTo(404);
        assertThat(call(HttpMethod.DELETE, "/api/v1/users/me/addresses/" + aAddress, null, b.token()).getStatusCode().value()).isEqualTo(404);
        assertThat(data(call(HttpMethod.GET, "/api/v1/users/me/addresses", null, b.token())).size()).isZero();
        assertThat(data(call(HttpMethod.GET, "/api/v1/users/me/addresses", null, a.token())).get(0).path("line1").asText()).isEqualTo("12 MG Road");
        assertThat(call(HttpMethod.POST, "/api/v1/notifications/" + UUID.randomUUID() + "/read", null, b.token()).getStatusCode().value()).isEqualTo(404);
        // profile validation: another customer's email can't be taken
        ResponseEntity<String> steal = call(HttpMethod.PUT, "/api/v1/users/me", Map.of("name", "Bee", "email", a.email()), b.token());
        assertThat(steal.getStatusCode().value()).isEqualTo(409);
        assertThat(steal.getBody()).contains("EMAIL_ALREADY_EXISTS");
    }

    // ─── helpers ─────────────────────────────────────────────────────────

    private Customer customer() {
        String phone = nextPhone();
        String email = "cust" + phone + "@test.local";
        ResponseEntity<String> res = call(HttpMethod.POST, "/api/v1/auth/register",
            Map.of("phone", phone, "email", email, "name", "Customer Test", "userType", "CUSTOMER", "password", PW), null);
        assertThat(res.getStatusCode().value()).as(res.getBody()).isEqualTo(200);
        JsonNode d = data(res);
        return new Customer(d.path("accessToken").asText(), UUID.fromString(d.path("user").path("id").asText()), d.path("refreshToken").asText(), email);
    }

    /** A seller product + listing with {@code stock} seller-held units; approved when {@code approved}. */
    private Item item(int stock, boolean approved) {
        String phone = nextPhone();
        ResponseEntity<String> reg = call(HttpMethod.POST, "/api/v1/sellers/register-business",
            Map.of("companyName", "Store Seller " + phone, "email", "seller" + phone + "@test.local", "phone", phone, "password", PW), null);
        assertThat(reg.getStatusCode().value()).as(reg.getBody()).isEqualTo(201);
        UUID sellerId = UUID.fromString(data(reg).path("seller").path("id").asText());
        sellers.findById(sellerId).ifPresent(s -> { s.setStatus(SellerStatus.VERIFIED); sellers.save(s); });
        String token = data(reg).path("accessToken").asText();

        String sku = "STORE-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        ResponseEntity<String> p = call(HttpMethod.POST, "/api/v1/products", Map.of("title", "Robot " + sku, "categoryId", categoryId,
            "variants", new Object[]{Map.of("sku", sku, "variantAttributes", "{\"color\":\"Olive\"}")}), token);
        assertThat(p.getStatusCode().value()).as(p.getBody()).isEqualTo(200);
        UUID productId = UUID.fromString(data(p).path("id").asText());
        JsonNode mine = data(call(HttpMethod.GET, "/api/v1/products/mine/" + productId, null, token));
        UUID variantId = UUID.fromString(mine.path("variants").get(0).path("id").asText());
        ResponseEntity<String> l = call(HttpMethod.POST, "/api/v1/listings", Map.of("variantId", variantId, "mrpPaisa", 50000, "sellingPricePaisa", 45000), token);
        assertThat(l.getStatusCode().value()).as(l.getBody()).isEqualTo(200);
        ResponseEntity<String> adj = call(HttpMethod.POST, "/api/v1/inventory/adjust",
            Map.of("variantId", variantId, "qtyChange", stock, "eventType", "STOCK_IN", "reason", "Opening stock"), token);
        assertThat(adj.getStatusCode().value()).as(adj.getBody()).isEqualTo(200);
        if (approved) jdbc.update("UPDATE catalog_schema.products SET status = 'APPROVED' WHERE id = ?", productId);
        return new Item(token, productId, mine.path("slug").asText(), variantId, UUID.fromString(data(l).path("id").asText()), sku);
    }

    private ResponseEntity<String> addToCart(Customer c, Item i, int qty) {
        return call(HttpMethod.POST, "/api/v1/cart/items", Map.of("variantId", i.variantId(), "sellerListingId", i.listingId(), "qty", qty), c.token());
    }

    private String address(Customer c) {
        ResponseEntity<String> res = call(HttpMethod.POST, "/api/v1/users/me/addresses",
            Map.of("label", "Home", "line1", "12 MG Road", "city", "Pune", "state", "Maharashtra", "pincode", "411001", "isDefault", true), c.token());
        assertThat(res.getStatusCode().value()).as(res.getBody()).isEqualTo(200);
        return data(res).path("id").asText();
    }

    private void setOrderStatus(String orderId, OrderStatus status) {
        orders.findById(UUID.fromString(orderId)).ifPresent(o -> { o.setStatus(status); orders.save(o); });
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
