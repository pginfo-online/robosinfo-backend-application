package com.ecommerce.marketplace.seller;

import com.ecommerce.marketplace.catalog.model.Category;
import com.ecommerce.marketplace.catalog.repository.CategoryRepository;
import com.ecommerce.marketplace.seller.model.SellerStatus;
import com.ecommerce.marketplace.seller.repository.SellerRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * End-to-end seller ownership, status gating and onboarding checks against a throwaway Postgres
 * (Testcontainers, see IntegrationTestBase). Never touches the shared/live database.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SellerOwnershipIntegrationTest extends com.ecommerce.marketplace.testsupport.IntegrationTestBase {

    private static final AtomicInteger PHONE = new AtomicInteger(900000000);

    @Autowired TestRestTemplate http;
    @Autowired ObjectMapper json;
    @Autowired SellerRepository sellers;
    @Autowired CategoryRepository categories;
    @Autowired com.ecommerce.marketplace.order.repository.OrderRepository orders;
    @Autowired com.ecommerce.marketplace.order.repository.OrderItemRepository orderItems;
    @Autowired com.ecommerce.marketplace.returns.repository.ReturnRequestRepository returnRequests;
    @Autowired com.ecommerce.marketplace.review.repository.ReviewRepository reviews;
    @Autowired com.ecommerce.marketplace.notification.repository.NotificationLogRepository notifications;
    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;

    UUID categoryId;
    Session sellerA;
    Session sellerB;

    record Session(String token, UUID sellerId, String email) {}

    @BeforeAll
    void setUp() {
        categoryId = categories.save(Category.builder().name("Test Cat").slug("test-cat-" + UUID.randomUUID()).build()).getId();
        sellerA = verified(register("Alpha Traders"));
        sellerB = verified(register("Beta Traders"));
    }

    // ─── Auth ────────────────────────────────────────────────────────────

    @Test
    void unauthenticatedRequestsGet401() {
        assertThat(call(HttpMethod.GET, "/api/v1/sellers/me", null, null).getStatusCode().value()).isEqualTo(401);
    }

    @Test
    void sellerLoginReturnsSessionWithGatingState() {
        Session fresh = register("Gamma Traders");
        ResponseEntity<String> res = call(HttpMethod.POST, "/api/v1/sellers/auth/login",
            Map.of("email", fresh.email(), "password", "Secret@123"), null);
        assertThat(res.getStatusCode().value()).isEqualTo(200);
        JsonNode data = data(res);
        assertThat(data.path("accessToken").asText()).isNotBlank();
        assertThat(data.path("access").path("nextStep").asText()).isEqualTo("COMPLETE_ONBOARDING");
        assertThat(data.path("access").path("canOperate").asBoolean()).isFalse();
    }

    @Test
    void nonSellerCannotLogIntoSellerPanel() {
        String phone = nextPhone();
        String email = "cust" + phone + "@test.local";
        ResponseEntity<String> reg = call(HttpMethod.POST, "/api/v1/auth/register",
            Map.of("phone", phone, "email", email, "name", "Cust", "userType", "CUSTOMER", "password", "Secret@123"), null);
        assertThat(reg.getStatusCode().is2xxSuccessful()).isTrue();
        ResponseEntity<String> res = call(HttpMethod.POST, "/api/v1/sellers/auth/login",
            Map.of("email", email, "password", "Secret@123"), null);
        assertThat(res.getStatusCode().value()).isEqualTo(403);
        assertThat(res.getBody()).contains("NOT_A_SELLER");
    }

    // ─── Ownership ───────────────────────────────────────────────────────

    @Test
    void sellerCannotModifyAnotherSellersProduct() {
        UUID productId = createProduct(sellerA, "SKU-" + UUID.randomUUID());
        Map<String, Object> update = Map.of("title", "Hijacked", "categoryId", categoryId);

        assertThat(call(HttpMethod.PUT, "/api/v1/products/" + productId, update, sellerB.token()).getStatusCode().value()).isEqualTo(404);
        assertThat(call(HttpMethod.DELETE, "/api/v1/products/" + productId, null, sellerB.token()).getStatusCode().value()).isEqualTo(404);
        assertThat(call(HttpMethod.PUT, "/api/v1/products/" + productId,
            Map.of("title", "Renamed by owner", "categoryId", categoryId), sellerA.token()).getStatusCode().value()).isEqualTo(200);
    }

    @Test
    void sellerCannotSeeAnotherSellersListing() {
        UUID productId = createProduct(sellerA, "SKU-" + UUID.randomUUID());
        // drafts are no longer public (404 to anonymous callers); the owning seller can still read it
        UUID variantId = UUID.fromString(data(call(HttpMethod.GET, "/api/v1/products/" + productId, null, sellerA.token()))
            .path("variants").get(0).path("id").asText());
        ResponseEntity<String> created = call(HttpMethod.POST, "/api/v1/listings",
            Map.of("variantId", variantId, "mrpPaisa", 10000, "sellingPricePaisa", 9000), sellerA.token());
        assertThat(created.getStatusCode().value()).isEqualTo(200);
        UUID listingId = UUID.fromString(data(created).path("id").asText());

        assertThat(call(HttpMethod.GET, "/api/v1/listings/" + listingId, null, sellerB.token()).getStatusCode().value()).isEqualTo(404);
        assertThat(call(HttpMethod.DELETE, "/api/v1/listings/" + listingId, null, sellerB.token()).getStatusCode().value()).isEqualTo(404);
        assertThat(call(HttpMethod.GET, "/api/v1/listings/" + listingId, null, sellerA.token()).getStatusCode().value()).isEqualTo(200);
    }

    @Test
    void unknownOrderItemAndReturnAre404ForSeller() {
        UUID random = UUID.randomUUID();
        assertThat(call(HttpMethod.GET, "/api/v1/orders/seller/" + random, null, sellerB.token()).getStatusCode().value()).isEqualTo(404);
        assertThat(call(HttpMethod.GET, "/api/v1/returns/" + random, null, sellerB.token()).getStatusCode().value()).isEqualTo(404);
    }

    @Test
    void sellerReturnsListIsScopedAndWorks() {
        // a fresh seller: other tests in this class create returns for seller A
        Session fresh = verified(register("Iota Traders"));
        ResponseEntity<String> res = call(HttpMethod.GET, "/api/v1/returns/seller", null, fresh.token());
        assertThat(res.getStatusCode().value()).isEqualTo(200);
        assertThat(data(res).path("totalCount").asLong()).isZero();
    }

    // ─── Status gating ───────────────────────────────────────────────────

    @Test
    void unverifiedSellerCannotCreateProducts() {
        Session pending = register("Delta Traders");
        ResponseEntity<String> res = call(HttpMethod.POST, "/api/v1/products",
            Map.of("title", "Nope", "categoryId", categoryId), pending.token());
        assertThat(res.getStatusCode().value()).isEqualTo(403);
        assertThat(res.getBody()).contains("SELLER_NOT_VERIFIED");
    }

    @Test
    void suspendedSellerCannotCreateProducts() {
        Session s = register("Epsilon Traders");
        setStatus(s, SellerStatus.SUSPENDED);
        ResponseEntity<String> res = call(HttpMethod.POST, "/api/v1/products",
            Map.of("title", "Nope", "categoryId", categoryId), s.token());
        assertThat(res.getStatusCode().value()).isEqualTo(403);
        assertThat(res.getBody()).contains("SELLER_SUSPENDED");
    }

    // ─── Onboarding ──────────────────────────────────────────────────────

    @Test
    void onboardingSaveSubmitLockAndResubmit() {
        Session s = register("Zeta Traders");
        String t = s.token();

        assertThat(data(call(HttpMethod.GET, "/api/v1/sellers/me/onboarding", null, t)).path("canSubmit").asBoolean()).isFalse();
        assertThat(call(HttpMethod.POST, "/api/v1/sellers/me/submit", null, t).getStatusCode().value()).isEqualTo(409);

        String pan = "ABCDE" + (1000 + Math.abs(s.sellerId().hashCode() % 9000)) + "F";
        assertThat(call(HttpMethod.PUT, "/api/v1/sellers/me/business",
            Map.of("businessName", "Zeta Traders", "businessType", "PROPRIETORSHIP", "panNumber", pan), t)
            .getStatusCode().value()).isEqualTo(200);
        assertThat(call(HttpMethod.POST, "/api/v1/sellers/me/documents",
            Map.of("documentType", "PAN_CARD", "fileUrl", "https://files.test/pan.pdf"), t).getStatusCode().value()).isEqualTo(200);
        assertThat(call(HttpMethod.POST, "/api/v1/sellers/me/bank-accounts",
            Map.of("accountHolder", "Zeta", "accountNumber", "123456789012", "ifscCode", "HDFC0001234", "bankName", "HDFC"), t)
            .getStatusCode().is2xxSuccessful()).isTrue();

        JsonNode summary = data(call(HttpMethod.GET, "/api/v1/sellers/me/onboarding", null, t));
        assertThat(summary.path("canSubmit").asBoolean()).isTrue();
        assertThat(summary.path("bankAccounts").get(0).path("isPrimary").asBoolean()).isTrue();

        assertThat(data(call(HttpMethod.POST, "/api/v1/sellers/me/submit", null, t)).path("status").asText()).isEqualTo("UNDER_REVIEW");
        // locked while under review
        ResponseEntity<String> again = call(HttpMethod.POST, "/api/v1/sellers/me/submit", null, t);
        assertThat(again.getStatusCode().value()).isEqualTo(409);
        assertThat(again.getBody()).contains("ONBOARDING_LOCKED");

        // rejected -> may edit and resubmit; reason surfaces in /me
        sellers.findById(s.sellerId()).ifPresent(seller -> {
            seller.setStatus(SellerStatus.REJECTED);
            seller.setRejectionReason("PAN card unreadable");
            sellers.save(seller);
        });
        JsonNode me = data(call(HttpMethod.GET, "/api/v1/sellers/auth/me", null, t));
        assertThat(me.path("access").path("nextStep").asText()).isEqualTo("RESUBMIT");
        assertThat(me.path("access").path("rejectionReason").asText()).isEqualTo("PAN card unreadable");
        assertThat(data(call(HttpMethod.POST, "/api/v1/sellers/me/submit", null, t)).path("status").asText()).isEqualTo("UNDER_REVIEW");
    }

    // ─── helpers ─────────────────────────────────────────────────────────

    private Session register(String company) {
        String phone = nextPhone();
        String email = "seller" + phone + "@test.local";
        ResponseEntity<String> res = call(HttpMethod.POST, "/api/v1/sellers/register-business",
            Map.of("companyName", company, "email", email, "phone", phone, "password", "Secret@123"), null);
        assertThat(res.getStatusCode().value()).as(res.getBody()).isEqualTo(201);
        JsonNode d = data(res);
        return new Session(d.path("accessToken").asText(), UUID.fromString(d.path("seller").path("id").asText()), email);
    }

    private Session verified(Session s) {
        setStatus(s, SellerStatus.VERIFIED);
        return s;
    }

    private void setStatus(Session s, SellerStatus status) {
        sellers.findById(s.sellerId()).ifPresent(seller -> {
            seller.setStatus(status);
            sellers.save(seller);
        });
    }

    private UUID createProduct(Session owner, String sku) {
        ResponseEntity<String> res = call(HttpMethod.POST, "/api/v1/products", Map.of(
            "title", "Widget " + sku, "categoryId", categoryId,
            "variants", new Object[]{Map.of("sku", sku, "variantAttributes", "{\"edition\":\"Standard\"}")}), owner.token());
        assertThat(res.getStatusCode().value()).as(res.getBody()).isEqualTo(200);
        return UUID.fromString(data(res).path("id").asText());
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

    // ─── Module ownership tests ──────────────────────────────────────────

    /** product + variant + active listing owned by {@code owner}; returns [productId, variantId, listingId] */
    private UUID[] productWithListing(Session owner) {
        UUID productId = createProduct(owner, "SKU-" + UUID.randomUUID());
        UUID variantId = UUID.fromString(data(call(HttpMethod.GET, "/api/v1/products/mine/" + productId, null, owner.token()))
            .path("variants").get(0).path("id").asText());
        ResponseEntity<String> listing = call(HttpMethod.POST, "/api/v1/listings",
            Map.of("variantId", variantId, "mrpPaisa", 120000, "sellingPricePaisa", 100000), owner.token());
        assertThat(listing.getStatusCode().value()).as(listing.getBody()).isEqualTo(200);
        return new UUID[]{productId, variantId, UUID.fromString(data(listing).path("id").asText())};
    }

    private UUID customerId() {
        String phone = nextPhone();
        ResponseEntity<String> reg = call(HttpMethod.POST, "/api/v1/auth/register",
            Map.of("phone", phone, "email", "c" + phone + "@test.local", "name", "Customer Test", "userType", "CUSTOMER", "password", "Secret@123"), null);
        return UUID.fromString(data(reg).path("user").path("id").asText());
    }

    /** A PAID order with one item for {@code owner}; returns the order item. */
    private com.ecommerce.marketplace.order.model.OrderItem paidOrderItem(Session owner, UUID variantId, UUID listingId, long totalPaisa) {
        var order = new com.ecommerce.marketplace.order.model.Order();
        order.setOrderNumber("ORD-" + UUID.randomUUID().toString().substring(0, 8));
        order.setCustomerId(customerId());
        order.setStatus(com.ecommerce.marketplace.order.model.OrderStatus.PAID);
        order.setShippingAddressSnapshot("{\"recipientName\":\"Asha\",\"city\":\"Pune\",\"pincode\":\"411001\"}");
        order.setSubtotalPaisa(totalPaisa);
        order.setTaxPaisa(0L);
        order.setShippingPaisa(0L);
        order.setTotalPaisa(totalPaisa);
        order.setIdempotencyKey(UUID.randomUUID());
        order = orders.save(order);
        var item = new com.ecommerce.marketplace.order.model.OrderItem();
        item.setOrder(order);
        item.setVariantId(variantId);
        item.setSellerId(owner.sellerId());
        item.setSellerListingId(listingId);
        item.setProductSnapshot("{\"title\":\"Widget\",\"sku\":\"W-1\"}");
        item.setQty(1);
        item.setUnitPricePaisa(totalPaisa);
        item.setMrpPaisa(totalPaisa);
        item.setTaxPaisa(0L);
        item.setTotalPaisa(totalPaisa);
        item.setStatus(com.ecommerce.marketplace.order.model.OrderItemStatus.CREATED);
        return orderItems.save(item);
    }

    @Test
    void productsAreModeratedAndScopedToOwner() {
        UUID productId = createProduct(sellerA, "SKU-" + UUID.randomUUID());
        JsonNode mine = data(call(HttpMethod.GET, "/api/v1/products/mine/" + productId, null, sellerA.token()));
        assertThat(mine.path("status").asText()).isEqualTo("UNDER_REVIEW");
        assertThat(call(HttpMethod.GET, "/api/v1/products/mine/" + productId, null, sellerB.token()).getStatusCode().value()).isEqualTo(404);
        assertThat(call(HttpMethod.POST, "/api/v1/products/" + productId + "/variants",
            Map.of("sku", "B-" + UUID.randomUUID(), "variantAttributes", "{}"), sellerB.token()).getStatusCode().value()).isEqualTo(404);
        assertThat(call(HttpMethod.POST, "/api/v1/products/" + productId + "/images",
            Map.of("url", "https://img.test/a.png"), sellerB.token()).getStatusCode().value()).isEqualTo(404);
        JsonNode withImage = data(call(HttpMethod.POST, "/api/v1/products/" + productId + "/images",
            Map.of("url", "https://img.test/a.png"), sellerA.token()));
        assertThat(withImage.path("images").get(0).path("isPrimary").asBoolean()).isTrue();
        JsonNode listB = data(call(HttpMethod.GET, "/api/v1/products/mine?search=" + productId, null, sellerB.token()));
        assertThat(listB.path("totalCount").asLong()).isZero();
    }

    @Test
    void inventoryAdjustRequiresOwnListingAndValidEventType() {
        UUID[] p = productWithListing(sellerA);
        assertThat(call(HttpMethod.POST, "/api/v1/inventory/adjust",
            Map.of("variantId", p[1], "qtyChange", 5, "eventType", "STOCK_IN"), sellerB.token()).getStatusCode().value()).isEqualTo(404);
        assertThat(call(HttpMethod.POST, "/api/v1/inventory/adjust",
            Map.of("variantId", p[1], "qtyChange", 5, "eventType", "RESERVED"), sellerA.token()).getStatusCode().value()).isEqualTo(409);
        assertThat(call(HttpMethod.POST, "/api/v1/inventory/adjust",
            Map.of("variantId", p[1], "qtyChange", 50, "eventType", "STOCK_IN", "reason", "Initial"), sellerA.token()).getStatusCode().value()).isEqualTo(200);
        JsonNode stock = data(call(HttpMethod.GET, "/api/v1/inventory/my-stock?status=IN_STOCK", null, sellerA.token()));
        assertThat(stock.path("totalCount").asLong()).isGreaterThanOrEqualTo(1);
        JsonNode logs = data(call(HttpMethod.GET, "/api/v1/inventory/logs?variantId=" + p[1], null, sellerA.token()));
        assertThat(logs.path("totalCount").asLong()).isEqualTo(1);
    }

    @Test
    void orderItemStateMachineOwnershipAndTracking() {
        UUID[] p = productWithListing(sellerA);
        var item = paidOrderItem(sellerA, p[1], p[2], 100000);
        String base = "/api/v1/orders/seller/" + item.getId();
        assertThat(call(HttpMethod.POST, base + "/pack", null, sellerB.token()).getStatusCode().value()).isEqualTo(404);
        Map<String, Object> ship = Map.of("carrierName", "Delhivery", "trackingNumber", "DLV123");
        ResponseEntity<String> early = call(HttpMethod.POST, base + "/ship", ship, sellerA.token());
        assertThat(early.getStatusCode().value()).isEqualTo(409);
        assertThat(early.getBody()).contains("INVALID_TRANSITION");
        assertThat(data(call(HttpMethod.POST, base + "/pack", null, sellerA.token())).path("status").asText()).isEqualTo("PROCESSING");
        JsonNode shipped = data(call(HttpMethod.POST, base + "/ship", ship, sellerA.token()));
        assertThat(shipped.path("trackingNumber").asText()).isEqualTo("DLV123");
        assertThat(data(call(HttpMethod.GET, base, null, sellerA.token())).path("carrierName").asText()).isEqualTo("Delhivery");
        assertThat(call(HttpMethod.POST, base + "/cancel", Map.of("reason", "Already shipped late"), sellerA.token()).getStatusCode().value()).isEqualTo(409);

        // analytics + earnings reflect the real sale, scoped to the seller
        JsonNode dash = data(call(HttpMethod.GET, "/api/v1/sellers/me/analytics/dashboard", null, sellerA.token()));
        assertThat(dash.path("todaySalesPaisa").asLong()).isGreaterThanOrEqualTo(100000);
        assertThat(dash.path("slaDispatchRatePercent").asDouble()).isEqualTo(100.0);
        JsonNode dashB = data(call(HttpMethod.GET, "/api/v1/sellers/me/analytics/dashboard", null, sellerB.token()));
        assertThat(dashB.path("todaySalesPaisa").asLong()).isZero();
        JsonNode tx = data(call(HttpMethod.GET, "/api/v1/finance/transactions", null, sellerA.token())).path("data");
        JsonNode row = null;
        for (JsonNode t : tx) if (t.path("id").asText().equals(item.getId().toString())) row = t;
        assertThat(row).isNotNull();
        assertThat(row.path("commissionPaisa").asLong()).isEqualTo(10000); // 1000 bps of 100000
    }

    @Test
    void returnsDecidedOnlyByOwningSellerOnce() {
        UUID[] p = productWithListing(sellerA);
        var item = paidOrderItem(sellerA, p[1], p[2], 50000);
        var ret = new com.ecommerce.marketplace.returns.model.ReturnRequest();
        ret.setReturnNumber("RET-" + UUID.randomUUID().toString().substring(0, 8));
        ret.setCustomerId(item.getOrder().getCustomerId());
        ret.setOrderId(item.getOrder().getId());
        ret.setOrderItemId(item.getId());
        ret.setVariantId(p[1]);
        ret.setSellerId(sellerA.sellerId());
        ret.setReason(com.ecommerce.marketplace.returns.model.ReturnReason.DEFECTIVE);
        ret.setStatus(com.ecommerce.marketplace.returns.model.ReturnStatus.REQUESTED);
        ret = returnRequests.save(ret);
        assertThat(call(HttpMethod.POST, "/api/v1/returns/" + ret.getId() + "/approve", null, sellerB.token()).getStatusCode().value()).isEqualTo(404);
        assertThat(call(HttpMethod.POST, "/api/v1/returns/" + ret.getId() + "/approve", null, sellerA.token()).getStatusCode().value()).isEqualTo(200);
        assertThat(call(HttpMethod.POST, "/api/v1/returns/" + ret.getId() + "/reject?reason=x", null, sellerA.token()).getStatusCode().value()).isEqualTo(409);
        assertThat(data(call(HttpMethod.GET, "/api/v1/returns/seller?status=APPROVED", null, sellerA.token())).path("totalCount").asLong()).isGreaterThanOrEqualTo(1);
    }

    @Test
    void reviewsRespondOnlyByOwnerOnce() {
        UUID[] p = productWithListing(sellerA);
        var item = paidOrderItem(sellerA, p[1], p[2], 30000);
        var review = new com.ecommerce.marketplace.review.model.Review();
        review.setCustomerId(item.getOrder().getCustomerId());
        review.setProductId(p[0]);
        review.setVariantId(p[1]);
        review.setOrderId(item.getOrder().getId());
        review.setOrderItemId(item.getId());
        review.setRating(4);
        review.setSellerId(sellerA.sellerId());
        review.setIsVerifiedBuyer(true);
        review.setStatus(com.ecommerce.marketplace.review.model.ReviewStatus.APPROVED);
        review.setHelpfulVotes(0);
        review = reviews.save(review);
        String url = "/api/v1/reviews/" + review.getId() + "/seller-response";
        assertThat(call(HttpMethod.POST, url, Map.of("response", "Thanks"), sellerB.token()).getStatusCode().value()).isEqualTo(404);
        assertThat(call(HttpMethod.POST, url, Map.of("response", "Thanks!"), sellerA.token()).getStatusCode().value()).isEqualTo(200);
        assertThat(call(HttpMethod.POST, url, Map.of("response", "Again"), sellerA.token()).getStatusCode().value()).isEqualTo(409);
        JsonNode mine = data(call(HttpMethod.GET, "/api/v1/reviews/seller/me", null, sellerA.token()));
        assertThat(mine.path("data").get(0).path("productTitle").asText()).isNotBlank();
        assertThat(data(call(HttpMethod.GET, "/api/v1/reviews/seller/me", null, sellerB.token())).path("totalCount").asLong()).isZero();
    }

    @Test
    void notificationsReadStateIsPerUser() {
        UUID userA = sellers.findById(sellerA.sellerId()).orElseThrow().getUserId();
        var n = new com.ecommerce.marketplace.notification.model.NotificationLog();
        n.setUserId(userA);
        n.setType(com.ecommerce.marketplace.notification.model.NotificationType.PRODUCT_REVIEW);
        n.setChannel(com.ecommerce.marketplace.notification.model.NotificationChannel.IN_APP);
        n.setTitle("Product approved");
        n.setBody("Widget is live");
        n.setStatus(com.ecommerce.marketplace.notification.model.NotificationStatus.SENT);
        n.setSentAt(java.time.Instant.now());
        n = notifications.save(n);
        assertThat(call(HttpMethod.POST, "/api/v1/notifications/" + n.getId() + "/read", null, sellerB.token()).getStatusCode().value()).isEqualTo(404);
        long before = data(call(HttpMethod.GET, "/api/v1/notifications/me/unread-count", null, sellerA.token())).path("count").asLong();
        assertThat(before).isGreaterThanOrEqualTo(1);
        assertThat(call(HttpMethod.POST, "/api/v1/notifications/" + n.getId() + "/read", null, sellerA.token()).getStatusCode().value()).isEqualTo(200);
        assertThat(data(call(HttpMethod.GET, "/api/v1/notifications/me/unread-count", null, sellerA.token())).path("count").asLong()).isEqualTo(before - 1);
    }

    @Test
    void settingsPasswordAndEncryptedBankAccounts() {
        Session s = verified(register("Theta Traders"));
        ResponseEntity<String> wrong = call(HttpMethod.POST, "/api/v1/sellers/me/password",
            Map.of("currentPassword", "nope-nope", "newPassword", "NewSecret@456"), s.token());
        assertThat(wrong.getStatusCode().value()).isEqualTo(409);
        ResponseEntity<String> bank = call(HttpMethod.POST, "/api/v1/sellers/me/bank-accounts",
            Map.of("accountHolder", "Theta", "accountNumber", "998877665544", "ifscCode", "ICIC0001234", "bankName", "ICICI"), s.token());
        assertThat(bank.getStatusCode().is2xxSuccessful()).as(bank.getBody()).isTrue();
        assertThat(data(bank).path("maskedAccountNumber").asText()).endsWith("5544");
        String raw = jdbc.queryForObject("SELECT account_number_encrypted FROM seller_schema.seller_bank_accounts WHERE seller_id = ?",
            String.class, s.sellerId());
        assertThat(raw).startsWith("enc:v1:").doesNotContain("998877665544");
        assertThat(call(HttpMethod.POST, "/api/v1/sellers/me/password",
            Map.of("currentPassword", "Secret@123", "newPassword", "NewSecret@456"), s.token()).getStatusCode().value()).isEqualTo(200);
        assertThat(call(HttpMethod.POST, "/api/v1/sellers/auth/login",
            Map.of("email", s.email(), "password", "NewSecret@456"), null).getStatusCode().value()).isEqualTo(200);
    }

    @Test
    void supportTicketsAreOwnerOnly() {
        ResponseEntity<String> created = call(HttpMethod.POST, "/api/v1/support/tickets",
            Map.of("category", "ACCOUNT_ISSUE", "subject", "Payout question", "description", "When is my payout?"), sellerA.token());
        assertThat(created.getStatusCode().is2xxSuccessful()).as(created.getBody()).isTrue();
        String id = data(created).path("id").asText();
        assertThat(call(HttpMethod.GET, "/api/v1/support/tickets/" + id, null, sellerB.token()).getStatusCode().value()).isEqualTo(404);
        assertThat(call(HttpMethod.POST, "/api/v1/support/tickets/" + id + "/messages",
            Map.of("message", "hijack", "isInternalNote", true), sellerB.token()).getStatusCode().value()).isEqualTo(404);
        assertThat(call(HttpMethod.POST, "/api/v1/support/tickets/" + id + "/messages",
            Map.of("message", "Any update?"), sellerA.token()).getStatusCode().is2xxSuccessful()).isTrue();
    }

    @Test
    void invalidInputIsRejectedWith400() {
        // weak password at registration
        ResponseEntity<String> weak = call(HttpMethod.POST, "/api/v1/sellers/register-business",
            Map.of("companyName", "Weak Pass Co", "email", "weak" + UUID.randomUUID() + "@test.local", "phone", "9123456780", "password", "abcdefgh"), null);
        assertThat(weak.getStatusCode().value()).isEqualTo(400);
        assertThat(weak.getBody()).contains("VALIDATION_FAILED").contains("password");
        // bad store settings
        ResponseEntity<String> store = call(HttpMethod.PUT, "/api/v1/sellers/me/store-settings",
            Map.of("supportEmail", "not-an-email", "supportPhone", "12345", "returnPolicyDays", 500), sellerA.token());
        assertThat(store.getStatusCode().value()).isEqualTo(400);
        assertThat(store.getBody()).contains("supportEmail").contains("supportPhone").contains("returnPolicyDays");
        // malformed path id and unknown enum value: 400, not 500
        assertThat(call(HttpMethod.GET, "/api/v1/orders/seller/not-a-uuid", null, sellerA.token()).getStatusCode().value()).isEqualTo(400);
        assertThat(call(HttpMethod.POST, "/api/v1/support/tickets",
            Map.of("category", "NOT_A_CATEGORY", "subject", "Hello there", "description", "Some description"), sellerA.token()).getStatusCode().value()).isEqualTo(400);
        // out-of-range safety stock and too-short cancel reason
        assertThat(call(HttpMethod.PUT, "/api/v1/inventory/" + UUID.randomUUID() + "/safety-stock",
            Map.of("safetyStock", -1), sellerA.token()).getStatusCode().value()).isEqualTo(400);
        assertThat(call(HttpMethod.POST, "/api/v1/orders/seller/" + UUID.randomUUID() + "/cancel",
            Map.of("reason", "no"), sellerA.token()).getStatusCode().value()).isEqualTo(400);
        // short review response
        assertThat(call(HttpMethod.POST, "/api/v1/reviews/" + UUID.randomUUID() + "/seller-response",
            Map.of("response", "x"), sellerA.token()).getStatusCode().value()).isEqualTo(400);
    }
}
