package com.ecommerce.marketplace.wms;

import com.ecommerce.marketplace.catalog.model.Category;
import com.ecommerce.marketplace.catalog.repository.CategoryRepository;
import com.ecommerce.marketplace.inventory.repository.InventoryRepository;
import com.ecommerce.marketplace.order.model.Order;
import com.ecommerce.marketplace.order.model.OrderItem;
import com.ecommerce.marketplace.order.model.OrderItemStatus;
import com.ecommerce.marketplace.order.model.OrderStatus;
import com.ecommerce.marketplace.order.repository.OrderItemRepository;
import com.ecommerce.marketplace.order.repository.OrderRepository;
import com.ecommerce.marketplace.returns.model.ReturnReason;
import com.ecommerce.marketplace.returns.model.ReturnRequest;
import com.ecommerce.marketplace.returns.model.ReturnStatus;
import com.ecommerce.marketplace.returns.repository.ReturnRequestRepository;
import com.ecommerce.marketplace.seller.model.SellerStatus;
import com.ecommerce.marketplace.seller.repository.SellerRepository;
import com.ecommerce.marketplace.testsupport.IntegrationTestBase;
import com.ecommerce.marketplace.warehouse.model.Warehouse;
import com.ecommerce.marketplace.warehouse.repository.WarehouseRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Warehouse panel: staff scoping and one cross-warehouse ownership check per module
 * (Postgres + Redis via Testcontainers, never the live database).
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class WarehouseOwnershipIntegrationTest extends IntegrationTestBase {

    private static final AtomicInteger PHONE = new AtomicInteger(700000000);
    private static final String PW = "Secret@123";

    @Autowired TestRestTemplate http;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired WarehouseRepository warehouses;
    @Autowired CategoryRepository categories;
    @Autowired SellerRepository sellers;
    @Autowired OrderRepository orders;
    @Autowired OrderItemRepository orderItems;
    @Autowired ReturnRequestRepository returnRequests;
    @Autowired InventoryRepository inventory;
    @Autowired com.ecommerce.marketplace.wms.service.WarehouseShipmentService warehouseShipments;
    @Autowired com.ecommerce.marketplace.delivery.repository.ShipmentRepository shipmentRepo;
    @Autowired com.ecommerce.marketplace.payment.repository.PaymentIntentRepository paymentIntents;
    @org.springframework.beans.factory.annotation.Value("${app.razorpay.webhook-secret:}") String webhookSecret;

    record Staff(String token, UUID userId, String email) {}
    record SellerCtx(String token, UUID sellerId) {}

    UUID w1;
    UUID w2;
    Staff staff1;
    Staff staff2;
    UUID categoryId;

    @BeforeAll
    void setUp() {
        w1 = warehouse("WH1");
        w2 = warehouse("WH2");
        staff1 = staff(w1);
        staff2 = staff(w2);
        categoryId = categories.save(Category.builder().name("WMS Cat").slug("wms-cat-" + UUID.randomUUID()).build()).getId();
    }

    // ─── 1. Staff auth + scoping ─────────────────────────────────────────
    @Test
    void staffAuthAndWarehouseScoping() {
        Staff unassigned = staff(null);
        JsonNode me = data(call(HttpMethod.GET, "/api/v1/wms/auth/me", null, unassigned.token()));
        assertThat(me.path("access").path("nextStep").asText()).isEqualTo("NOT_ASSIGNED");
        ResponseEntity<String> blocked = call(HttpMethod.GET, "/api/v1/wms/dashboard", null, unassigned.token());
        assertThat(blocked.getStatusCode().value()).isEqualTo(403);
        assertThat(blocked.getBody()).contains("WAREHOUSE_NOT_ASSIGNED");

        String phone = nextPhone();
        call(HttpMethod.POST, "/api/v1/auth/register", Map.of("phone", phone, "email", "c" + phone + "@test.local", "name", "Cust",
            "userType", "CUSTOMER", "password", PW), null);
        ResponseEntity<String> customer = call(HttpMethod.POST, "/api/v1/wms/auth/login", Map.of("email", "c" + phone + "@test.local", "password", PW), null);
        assertThat(customer.getStatusCode().value()).isEqualTo(403);
        assertThat(customer.getBody()).contains("NOT_WAREHOUSE_STAFF");

        assertThat(data(call(HttpMethod.GET, "/api/v1/wms/auth/me", null, staff1.token())).path("warehouse").path("id").asText()).isEqualTo(w1.toString());
        // legacy endpoints that took a client warehouse id are admin-only now
        assertThat(call(HttpMethod.GET, "/api/v1/warehouse/" + w2 + "/grns", null, staff1.token()).getStatusCode().value()).isEqualTo(403);
    }

    // ─── 2. Dashboard ────────────────────────────────────────────────────
    @Test
    void dashboardCountsOnlyOwnWarehouse() {
        SellerCtx s = seller("Dash Traders");
        String sku = product(s);
        long before1 = data(call(HttpMethod.GET, "/api/v1/wms/dashboard", null, staff1.token())).path("inboundPending").asLong();
        long before2 = data(call(HttpMethod.GET, "/api/v1/wms/dashboard", null, staff2.token())).path("inboundPending").asLong();
        expected(staff2, s, sku, 4);
        assertThat(data(call(HttpMethod.GET, "/api/v1/wms/dashboard", null, staff2.token())).path("inboundPending").asLong()).isEqualTo(before2 + 1);
        assertThat(data(call(HttpMethod.GET, "/api/v1/wms/dashboard", null, staff1.token())).path("inboundPending").asLong()).isEqualTo(before1);
    }

    // ─── 3. Inbound / GRN ────────────────────────────────────────────────
    @Test
    void inboundReceiptsAreWarehouseScoped() {
        SellerCtx s = seller("Inbound Traders");
        String sku = product(s);
        JsonNode grn = expected(staff1, s, sku, 12);
        String id = grn.path("id").asText();
        String itemId = grn.path("items").get(0).path("id").asText();
        assertThat(call(HttpMethod.GET, "/api/v1/wms/inbound/" + id, null, staff2.token()).getStatusCode().value()).isEqualTo(404);
        Map<String, Object> receive = Map.of("complete", true, "items", List.of(Map.of("itemId", itemId, "receivedQty", 10, "damagedQty", 2)));
        assertThat(call(HttpMethod.POST, "/api/v1/wms/inbound/" + id + "/receive", receive, staff2.token()).getStatusCode().value()).isEqualTo(404);
        assertThat(call(HttpMethod.POST, "/api/v1/wms/inbound/" + id + "/receive",
            Map.of("complete", false, "items", List.of(Map.of("itemId", itemId, "receivedQty", 1, "damagedQty", 2))), staff1.token())
            .getStatusCode().value()).isEqualTo(409);
        JsonNode done = data(call(HttpMethod.POST, "/api/v1/wms/inbound/" + id + "/receive", receive, staff1.token()));
        assertThat(done.path("status").asText()).isEqualTo("COMPLETED");
        assertThat(done.path("hasDiscrepancy").asBoolean()).isTrue();
        JsonNode stock = data(call(HttpMethod.GET, "/api/v1/wms/inventory/sku?code=" + sku, null, staff1.token()));
        assertThat(stock.get(0).path("physicalQty").asInt()).isEqualTo(8);
        assertThat(data(call(HttpMethod.GET, "/api/v1/wms/inventory/sku?code=" + sku, null, staff2.token())).size()).isZero();
        assertThat(data(call(HttpMethod.GET, "/api/v1/wms/inbound/discrepancies", null, staff1.token())).path("totalCount").asLong()).isGreaterThanOrEqualTo(1);
        // the seller can adjust warehouse-held stock: added units wait for putaway; removals only from unshelved units
        UUID variantId = UUID.fromString(done.path("items").get(0).path("variantId").asText());
        ResponseEntity<String> sellerAdd = call(HttpMethod.POST, "/api/v1/inventory/adjust",
            Map.of("variantId", variantId, "qtyChange", 5, "eventType", "STOCK_IN"), s.token());
        assertThat(sellerAdd.getStatusCode().value()).isEqualTo(200);
        JsonNode afterAdd = data(call(HttpMethod.GET, "/api/v1/wms/inventory/sku?code=" + sku, null, staff1.token())).get(0);
        assertThat(afterAdd.path("physicalQty").asInt()).isEqualTo(13);
        String shelf = bin(staff1, "S1");
        assertThat(call(HttpMethod.POST, "/api/v1/wms/putaway",
            Map.of("inventoryId", afterAdd.path("inventoryId").asText(), "binCode", shelf, "qty", 10), staff1.token()).getStatusCode().value()).isEqualTo(200);
        ResponseEntity<String> tooMany = call(HttpMethod.POST, "/api/v1/inventory/adjust",
            Map.of("variantId", variantId, "qtyChange", -4, "eventType", "STOCK_OUT"), s.token());
        assertThat(tooMany.getStatusCode().value()).isEqualTo(409);
        assertThat(tooMany.getBody()).contains("UNITS_ON_SHELVES");
        assertThat(call(HttpMethod.POST, "/api/v1/inventory/adjust",
            Map.of("variantId", variantId, "qtyChange", -3, "eventType", "STOCK_OUT"), s.token()).getStatusCode().value()).isEqualTo(200);
    }

    // ─── 4. Putaway + bins ───────────────────────────────────────────────
    @Test
    void putawayAndBinsAreWarehouseScoped() {
        Stocked st = stocked(staff1, "Putaway Traders", 8);
        String bin = bin(staff1, "A1");
        assertThat(call(HttpMethod.GET, "/api/v1/wms/bins/lookup?code=" + bin, null, staff2.token()).getStatusCode().value()).isEqualTo(404);
        assertThat(call(HttpMethod.POST, "/api/v1/wms/putaway", Map.of("inventoryId", st.inventoryId(), "binCode", bin, "qty", 5), staff2.token())
            .getStatusCode().value()).isEqualTo(404);
        assertThat(call(HttpMethod.POST, "/api/v1/wms/putaway", Map.of("inventoryId", st.inventoryId(), "binCode", bin, "qty", 9), staff1.token())
            .getStatusCode().value()).isEqualTo(409);
        JsonNode after = data(call(HttpMethod.POST, "/api/v1/wms/putaway", Map.of("inventoryId", st.inventoryId(), "binCode", bin, "qty", 5), staff1.token()));
        assertThat(after.path("stock").path("binnedQty").asInt()).isEqualTo(5);
        assertThat(after.path("stock").path("awaitingPutaway").asInt()).isEqualTo(3);
        assertThat(data(call(HttpMethod.GET, "/api/v1/wms/bins/lookup?code=" + bin, null, staff1.token())).path("contents").get(0).path("qty").asInt()).isEqualTo(5);
    }

    // ─── 5. Inventory: adjustments, cycle count, history ─────────────────
    @Test
    void inventoryChangesAreWarehouseScoped() {
        Stocked st = stocked(staff1, "Count Traders", 8);
        String bin = bin(staff1, "B1");
        call(HttpMethod.POST, "/api/v1/wms/putaway", Map.of("inventoryId", st.inventoryId(), "binCode", bin, "qty", 8), staff1.token());
        Map<String, Object> damage = Map.of("inventoryId", st.inventoryId(), "binCode", bin, "eventType", "DAMAGED", "qtyChange", -1, "reason", "Crushed box");
        assertThat(call(HttpMethod.POST, "/api/v1/wms/inventory/adjust", damage, staff2.token()).getStatusCode().value()).isEqualTo(404);
        assertThat(call(HttpMethod.POST, "/api/v1/wms/inventory/adjust",
            Map.of("inventoryId", st.inventoryId(), "binCode", bin, "eventType", "DAMAGED", "qtyChange", -1, "reason", ""), staff1.token())
            .getStatusCode().value()).isEqualTo(400);
        assertThat(data(call(HttpMethod.POST, "/api/v1/wms/inventory/adjust", damage, staff1.token())).path("stock").path("physicalQty").asInt()).isEqualTo(7);
        JsonNode count = data(call(HttpMethod.POST, "/api/v1/wms/inventory/cycle-count",
            Map.of("inventoryId", st.inventoryId(), "binCode", bin, "countedQty", 5), staff1.token()));
        assertThat(count.path("variance").asInt()).isEqualTo(-2);
        assertThat(data(call(HttpMethod.GET, "/api/v1/wms/inventory/" + st.inventoryId(), null, staff1.token())).path("stock").path("physicalQty").asInt()).isEqualTo(5);
        assertThat(call(HttpMethod.GET, "/api/v1/wms/inventory/" + st.inventoryId(), null, staff2.token()).getStatusCode().value()).isEqualTo(404);
        assertThat(data(call(HttpMethod.GET, "/api/v1/wms/inventory/history?inventoryId=" + st.inventoryId(), null, staff1.token())).path("totalCount").asLong()).isGreaterThanOrEqualTo(3);
        assertThat(data(call(HttpMethod.GET, "/api/v1/wms/inventory/history?inventoryId=" + st.inventoryId(), null, staff2.token())).path("totalCount").asLong()).isZero();
    }

    @Test
    void sellerAnnouncesStockToTheWarehouseHoldingTheSku() {
        Stocked st = stocked(staff1, "Send Traders", 2);
        ResponseEntity<String> res = call(HttpMethod.POST, "/api/v1/inventory/send-to-warehouse",
            Map.of("variantId", st.variantId(), "qty", 3, "reference", "DLV-55"), st.seller().token());
        assertThat(res.getStatusCode().value()).as(res.getBody()).isEqualTo(200);
        String grn = data(res).path("grnNumber").asText();
        assertThat(data(call(HttpMethod.GET, "/api/v1/wms/inbound?status=EXPECTED", null, staff1.token())).toString()).contains(grn, "DLV-55");
        assertThat(data(call(HttpMethod.GET, "/api/v1/wms/inbound?status=EXPECTED", null, staff2.token())).toString()).doesNotContain(grn);
        // a seller who doesn't hold this SKU in a warehouse can't announce it
        ResponseEntity<String> other = call(HttpMethod.POST, "/api/v1/inventory/send-to-warehouse",
            Map.of("variantId", st.variantId(), "qty", 1), seller("Other Send").token());
        assertThat(other.getStatusCode().value()).isEqualTo(409);
        assertThat(other.getBody()).contains("NOT_WAREHOUSE_STOCK");
    }

    // ─── 6. Outbound: pick, pack, handover ───────────────────────────────
    @Test
    void outboundIsWarehouseScopedAndFollowsStateMachines() {
        Stocked st = stocked(staff1, "Ship Traders", 5);
        String bin = bin(staff1, "C1");
        call(HttpMethod.POST, "/api/v1/wms/putaway", Map.of("inventoryId", st.inventoryId(), "binCode", bin, "qty", 5), staff1.token());
        OrderItem item = paidItem(st, w1, 2);

        JsonNode own = data(call(HttpMethod.GET, "/api/v1/wms/shipments?stage=READY", null, staff1.token()));
        String shipmentId = findShipment(own, item.getOrder().getOrderNumber());
        assertThat(shipmentId).isNotNull();
        assertThat(findShipment(data(call(HttpMethod.GET, "/api/v1/wms/shipments", null, staff2.token())), item.getOrder().getOrderNumber())).isNull();

        JsonNode pl = data(call(HttpMethod.POST, "/api/v1/wms/picklists", Map.of("shipmentIds", List.of(shipmentId)), staff1.token()));
        String plId = pl.path("id").asText();
        assertThat(call(HttpMethod.POST, "/api/v1/wms/picklists/" + plId + "/scan", Map.of("sku", st.sku()), staff2.token()).getStatusCode().value()).isEqualTo(404);
        Map<String, Object> packReq = Map.of("weightGrams", 500);
        assertThat(call(HttpMethod.POST, "/api/v1/wms/shipments/" + shipmentId + "/pack", packReq, staff1.token()).getStatusCode().value()).isEqualTo(409);
        assertThat(call(HttpMethod.POST, "/api/v1/wms/picklists/" + plId + "/scan", Map.of("sku", "NOPE-" + UUID.randomUUID()), staff1.token()).getStatusCode().value()).isEqualTo(409);
        JsonNode picked = data(call(HttpMethod.POST, "/api/v1/wms/picklists/" + plId + "/scan", Map.of("sku", st.sku(), "binCode", bin, "qty", 2), staff1.token()));
        assertThat(picked.path("status").asText()).isEqualTo("PICKED");

        assertThat(call(HttpMethod.POST, "/api/v1/wms/shipments/" + shipmentId + "/pack", packReq, staff2.token()).getStatusCode().value()).isEqualTo(404);
        Map<String, Object> handover = Map.of("carrierName", "Delhivery", "trackingNumber", "DLV-998");
        assertThat(call(HttpMethod.POST, "/api/v1/wms/shipments/" + shipmentId + "/handover", handover, staff1.token()).getStatusCode().value()).isEqualTo(409);
        assertThat(data(call(HttpMethod.POST, "/api/v1/wms/shipments/" + shipmentId + "/pack", packReq, staff1.token())).path("stage").asText()).isEqualTo("PACKED");
        assertThat(orderItems.findById(item.getId()).orElseThrow().getStatus()).isEqualTo(OrderItemStatus.PROCESSING);
        JsonNode shipped = data(call(HttpMethod.POST, "/api/v1/wms/shipments/" + shipmentId + "/handover", handover, staff1.token()));
        assertThat(shipped.path("stage").asText()).isEqualTo("DISPATCHED");
        assertThat(shipped.path("trackingNumber").asText()).isEqualTo("DLV-998");
        OrderItem after = orderItems.findById(item.getId()).orElseThrow();
        assertThat(after.getStatus()).isEqualTo(OrderItemStatus.SHIPPED);
        assertThat(orders.findById(item.getOrder().getId()).orElseThrow().getStatus()).isEqualTo(OrderStatus.SHIPPED);
        assertThat(data(call(HttpMethod.GET, "/api/v1/wms/bins/lookup?code=" + bin, null, staff1.token())).path("bin").path("units").asInt()).isEqualTo(3);

        // after dispatch: courier steps through the shared policy, own warehouse only
        String ft = "/api/v1/fulfilment/shipments/" + shipmentId + "/transitions";
        JsonNode view = data(call(HttpMethod.GET, ft, null, staff1.token()));
        assertThat(view.path("status").asText()).isEqualTo("SHIPPED");
        assertThat(view.path("actorRole").asText()).isEqualTo("WAREHOUSE_STAFF");
        assertThat(view.path("transitions").toString()).contains("IN_TRANSIT").doesNotContain("DELIVERED");
        assertThat(call(HttpMethod.GET, ft, null, staff2.token()).getStatusCode().value()).isEqualTo(404);
        assertThat(call(HttpMethod.POST, ft, Map.of("to", "IN_TRANSIT"), staff2.token()).getStatusCode().value()).isEqualTo(404);
        // staff of this warehouse were told about the new order
        Long staffNotes = jdbc.queryForObject("SELECT COUNT(*) FROM notification_schema.notification_logs WHERE user_id = ? AND type = 'WAREHOUSE_TASK' AND title LIKE ?",
            Long.class, staff1.userId(), "%" + item.getOrder().getOrderNumber() + "%");
        assertThat(staffNotes).isEqualTo(1L);
        // skipped step
        ResponseEntity<String> skip = call(HttpMethod.POST, ft, Map.of("to", "DELIVERED"), staff1.token());
        assertThat(skip.getStatusCode().value()).isEqualTo(409);
        assertThat(skip.getBody()).contains("INVALID_TRANSITION");
        // after handover the seller can record the courier steps of a warehouse item too (seller panel → item transitions)
        String it = "/api/v1/fulfilment/items/" + item.getId() + "/transitions";
        assertThat(data(call(HttpMethod.GET, it, null, st.seller().token())).path("transitions").toString()).contains("IN_TRANSIT");
        assertThat(data(call(HttpMethod.POST, it, Map.of("to", "IN_TRANSIT"), st.seller().token())).path("status").asText()).isEqualTo("IN_TRANSIT");
        assertThat(data(call(HttpMethod.POST, ft, Map.of("to", "OUT_FOR_DELIVERY"), staff1.token())).path("status").asText()).isEqualTo("OUT_FOR_DELIVERY");
        assertThat(data(call(HttpMethod.POST, ft, Map.of("to", "DELIVERED"), staff1.token())).path("status").asText()).isEqualTo("DELIVERED");
        assertThat(orderItems.findById(item.getId()).orElseThrow().getStatus()).isEqualTo(OrderItemStatus.DELIVERED);
        assertThat(orders.findById(item.getOrder().getId()).orElseThrow().getStatus()).isEqualTo(OrderStatus.DELIVERED);
        JsonNode history = data(call(HttpMethod.GET, "/api/v1/fulfilment/shipments/" + shipmentId + "/history", null, staff1.token()));
        assertThat(history.toString()).contains("\"PICKED\"", "\"PACKED\"", "\"SHIPPED\"", "\"IN_TRANSIT\"", "\"DELIVERED\"", "WAREHOUSE_STAFF", "DLV-998");

        // the seller panel can't pack/ship warehouse-fulfilled items
        OrderItem second = paidItem(st, w1, 1);
        ResponseEntity<String> sellerPack = call(HttpMethod.POST, "/api/v1/orders/seller/" + second.getId() + "/pack", null, st.seller().token());
        assertThat(sellerPack.getStatusCode().value()).isEqualTo(409);
        assertThat(sellerPack.getBody()).contains("FULFILLED_BY_WAREHOUSE");

        // ...but the seller can take it over and ship it from their own stock while the warehouse hasn't started on it
        String it2 = "/api/v1/fulfilment/items/" + second.getId();
        assertThat(data(call(HttpMethod.GET, it2 + "/transitions", null, st.seller().token())).path("canShipYourself").asBoolean()).isTrue();
        assertThat(call(HttpMethod.POST, it2 + "/ship-yourself", null, staff1.token()).getStatusCode().value()).isEqualTo(403);
        assertThat(call(HttpMethod.POST, it2 + "/ship-yourself", null, seller("Nosy Traders").token()).getStatusCode().value()).isEqualTo(404);
        JsonNode mine = data(call(HttpMethod.POST, it2 + "/ship-yourself", null, st.seller().token()));
        assertThat(mine.path("fulfilmentType").asText()).isEqualTo("SELLER");
        assertThat(mine.path("transitions").toString()).contains("PACKED");
        assertThat(findShipment(data(call(HttpMethod.GET, "/api/v1/wms/shipments?stage=READY", null, staff1.token())), second.getOrder().getOrderNumber())).isNull();
        assertThat(data(call(HttpMethod.POST, it2 + "/transitions", Map.of("to", "PACKED"), st.seller().token())).path("status").asText()).isEqualTo("PACKED");
        assertThat(data(call(HttpMethod.POST, it2 + "/transitions", Map.of("to", "SHIPPED", "carrierName", "Shiprocket", "trackingNumber", "SR-1"),
            st.seller().token())).path("status").asText()).isEqualTo("SHIPPED");
        assertThat(call(HttpMethod.POST, it2 + "/ship-yourself", null, st.seller().token()).getStatusCode().value()).isEqualTo(409);
    }

    // ─── 7. Returns: receive, QC, restock ────────────────────────────────
    @Test
    void returnsAreWarehouseScopedAndRestockOnPass() {
        Stocked st = stocked(staff1, "Return Traders", 3);
        String bin = bin(staff1, "R1");
        OrderItem item = paidItem(st, w1, 1);
        ReturnRequest ret = new ReturnRequest();
        ret.setReturnNumber("RET-" + UUID.randomUUID().toString().substring(0, 8));
        ret.setCustomerId(item.getOrder().getCustomerId());
        ret.setOrderId(item.getOrder().getId());
        ret.setOrderItemId(item.getId());
        ret.setVariantId(st.variantId());
        ret.setSellerId(st.seller().sellerId());
        ret.setReason(ReturnReason.DEFECTIVE);
        ret.setStatus(ReturnStatus.APPROVED);
        ret = returnRequests.save(ret);
        String base = "/api/v1/wms/returns/" + ret.getId();

        assertThat(call(HttpMethod.GET, base, null, staff2.token()).getStatusCode().value()).isEqualTo(404);
        assertThat(call(HttpMethod.POST, base + "/receive", null, staff2.token()).getStatusCode().value()).isEqualTo(404);
        Map<String, Object> pass = Map.of("passed", true, "disposition", "RESTOCK_AS_NEW", "binCode", bin);
        assertThat(call(HttpMethod.POST, base + "/qc", pass, staff1.token()).getStatusCode().value()).isEqualTo(409);
        assertThat(data(call(HttpMethod.POST, base + "/receive", null, staff1.token())).path("status").asText()).isEqualTo("RECEIVED_AT_WAREHOUSE");
        assertThat(call(HttpMethod.POST, base + "/receive", null, staff1.token()).getStatusCode().value()).isEqualTo(409);
        assertThat(call(HttpMethod.POST, base + "/qc", pass, staff2.token()).getStatusCode().value()).isEqualTo(404);
        JsonNode qc = data(call(HttpMethod.POST, base + "/qc", pass, staff1.token()));
        assertThat(qc.path("status").asText()).isEqualTo("QC_PASSED");
        assertThat(inventory.findById(st.inventoryId()).orElseThrow().getPhysicalQty()).isEqualTo(4);
    }

    // ─── 8. Settings ─────────────────────────────────────────────────────
    @Test
    void settingsOnlyTouchTheCaller() {
        Staff me = staff(w1);
        String otherName = data(call(HttpMethod.GET, "/api/v1/wms/me/profile", null, staff2.token())).path("name").asText();
        assertThat(data(call(HttpMethod.PUT, "/api/v1/wms/me/profile", Map.of("name", "Renamed Picker"), me.token())).path("name").asText()).isEqualTo("Renamed Picker");
        assertThat(data(call(HttpMethod.GET, "/api/v1/wms/me/profile", null, staff2.token())).path("name").asText()).isEqualTo(otherName);
        assertThat(call(HttpMethod.POST, "/api/v1/wms/me/password", Map.of("currentPassword", "wrong-one1", "newPassword", "Better@456"), me.token())
            .getStatusCode().value()).isEqualTo(409);
        assertThat(call(HttpMethod.POST, "/api/v1/wms/me/password", Map.of("currentPassword", PW, "newPassword", "short"), me.token())
            .getStatusCode().value()).isEqualTo(400);
        assertThat(call(HttpMethod.POST, "/api/v1/wms/me/password", Map.of("currentPassword", PW, "newPassword", "Better@456"), me.token())
            .getStatusCode().value()).isEqualTo(200);
        assertThat(call(HttpMethod.POST, "/api/v1/wms/auth/login", Map.of("email", me.email(), "password", "Better@456"), null).getStatusCode().value()).isEqualTo(200);
    }

    // ─── Fix 1: shipments are created when payment succeeds ──────────────
    @Test
    void paymentSuccessCreatesWarehouseShipmentOnce() throws Exception {
        Stocked st = stocked(staff1, "Payment Traders", 3);
        OrderItem item = orderItem(st, w1, 1, OrderStatus.PAYMENT_PENDING);
        UUID orderId = item.getOrder().getId();
        String rzpOrder = "order_wms_" + UUID.randomUUID().toString().substring(0, 8);
        paymentIntents.save(com.ecommerce.marketplace.payment.model.PaymentIntent.builder().orderId(orderId).amountPaisa(45000L)
            .razorpayOrderId(rzpOrder).idempotencyKey(UUID.randomUUID()).build());
        assertThat(shipmentRepo.findByOrderId(orderId)).isEmpty();

        String payload = json.writeValueAsString(Map.of("event_id", "evt_" + UUID.randomUUID(), "event", "payment.captured",
            "payload", Map.of("payment", Map.of("entity", Map.of("order_id", rzpOrder, "id", "pay_" + UUID.randomUUID())))));
        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_JSON);
        if (webhookSecret != null && !webhookSecret.isBlank()) {
            javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
            mac.init(new javax.crypto.spec.SecretKeySpec(webhookSecret.getBytes(java.nio.charset.StandardCharsets.UTF_8), "HmacSHA256"));
            h.set("X-Razorpay-Signature", java.util.HexFormat.of().formatHex(mac.doFinal(payload.getBytes(java.nio.charset.StandardCharsets.UTF_8))));
        }
        ResponseEntity<String> hook = http.exchange("/webhooks/razorpay", HttpMethod.POST, new HttpEntity<>(payload, h), String.class);
        assertThat(hook.getStatusCode().is2xxSuccessful()).as(hook.getBody()).isTrue();
        assertThat(orders.findById(orderId).orElseThrow().getStatus()).isEqualTo(OrderStatus.PAID);

        var created = shipmentRepo.findByOrderId(orderId);
        assertThat(created).hasSize(1);
        assertThat(created.get(0).getWarehouseId()).isEqualTo(w1);
        // idempotent: a repeat confirmation and the backfill create nothing new
        warehouseShipments.createForOrder(orderId);
        warehouseShipments.backfill();
        assertThat(shipmentRepo.findByOrderId(orderId)).hasSize(1);
        assertThat(findShipment(data(call(HttpMethod.GET, "/api/v1/wms/shipments?stage=READY&size=100", null, staff1.token())), item.getOrder().getOrderNumber())).isNotNull();
        assertThat(findShipment(data(call(HttpMethod.GET, "/api/v1/wms/shipments?size=100", null, staff2.token())), item.getOrder().getOrderNumber())).isNull();
    }

    // ─── Fix 2: seller can't cancel once the item is on a pick list ─────
    @Test
    void sellerCannotCancelOnceOnPickList() {
        Stocked st = stocked(staff1, "Cancel Traders", 3);
        String bin = bin(staff1, "K1");
        call(HttpMethod.POST, "/api/v1/wms/putaway", Map.of("inventoryId", st.inventoryId(), "binCode", bin, "qty", 3), staff1.token());
        OrderItem item = paidItem(st, w1, 1);
        String path = "/api/v1/orders/seller/" + item.getId();
        assertThat(data(call(HttpMethod.GET, path, null, st.seller().token())).path("allowedActions").toString()).contains("CANCEL");

        String shipmentId = shipmentRepo.findByOrderId(item.getOrder().getId()).get(0).getId().toString();
        ResponseEntity<String> pl = call(HttpMethod.POST, "/api/v1/wms/picklists", Map.of("shipmentIds", List.of(shipmentId)), staff1.token());
        assertThat(pl.getStatusCode().value()).as(pl.getBody()).isEqualTo(200);

        JsonNode after = data(call(HttpMethod.GET, path, null, st.seller().token()));
        assertThat(after.path("allowedActions").toString()).doesNotContain("CANCEL");
        assertThat(after.path("inWarehouseFulfilment").asBoolean()).isTrue();
        ResponseEntity<String> cancel = call(HttpMethod.POST, path + "/cancel", Map.of("reason", "Customer changed mind"), st.seller().token());
        assertThat(cancel.getStatusCode().value()).isEqualTo(409);
        assertThat(cancel.getBody()).contains("ALREADY_IN_FULFILMENT");
        assertThat(orderItems.findById(item.getId()).orElseThrow().getStatus()).isEqualTo(OrderItemStatus.CREATED);
    }

    // ─── helpers ─────────────────────────────────────────────────────────
    record Stocked(SellerCtx seller, String sku, UUID variantId, UUID listingId, UUID inventoryId) {}

    private UUID warehouse(String prefix) {
        String code = prefix + "-" + UUID.randomUUID().toString().substring(0, 6).toUpperCase();
        Warehouse w = new Warehouse();
        w.setName("Warehouse " + code);
        w.setCode(code);
        w.setAddressLine1("1 Dock Road");
        w.setCity("Pune");
        w.setState("MH");
        w.setPincode("411001");
        w.setIsActive(true);
        return warehouses.save(w).getId();
    }

    /** Registers a user, grants ROLE_WAREHOUSE_STAFF scoped to {@code warehouseId} (or unscoped), and logs into the panel. */
    private Staff staff(UUID warehouseId) {
        String phone = nextPhone();
        String email = "staff" + phone + "@test.local";
        JsonNode reg = data(call(HttpMethod.POST, "/api/v1/auth/register",
            Map.of("phone", phone, "email", email, "name", "Staff " + phone, "userType", "CUSTOMER", "password", PW), null));
        UUID userId = UUID.fromString(reg.path("user").path("id").asText());
        jdbc.update("INSERT INTO identity_schema.user_roles (user_id, role, resource_type, resource_id) VALUES (?, 'ROLE_WAREHOUSE_STAFF', ?, ?)",
            userId, warehouseId == null ? null : "WAREHOUSE", warehouseId);
        ResponseEntity<String> login = call(HttpMethod.POST, "/api/v1/wms/auth/login", Map.of("email", email, "password", PW), null);
        assertThat(login.getStatusCode().value()).as(login.getBody()).isEqualTo(200);
        return new Staff(data(login).path("accessToken").asText(), userId, email);
    }

    private SellerCtx seller(String company) {
        String phone = nextPhone();
        ResponseEntity<String> res = call(HttpMethod.POST, "/api/v1/sellers/register-business",
            Map.of("companyName", company, "email", "seller" + phone + "@test.local", "phone", phone, "password", PW), null);
        assertThat(res.getStatusCode().value()).as(res.getBody()).isEqualTo(201);
        UUID sellerId = UUID.fromString(data(res).path("seller").path("id").asText());
        sellers.findById(sellerId).ifPresent(s -> { s.setStatus(SellerStatus.VERIFIED); sellers.save(s); });
        return new SellerCtx(data(res).path("accessToken").asText(), sellerId);
    }

    /** Creates a product + listing for the seller; returns the SKU. */
    private String product(SellerCtx s) {
        return listing(s)[0].toString();
    }

    private Object[] listing(SellerCtx s) {
        String sku = "WMS-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        ResponseEntity<String> p = call(HttpMethod.POST, "/api/v1/products", Map.of("title", "Crate " + sku, "categoryId", categoryId,
            "variants", new Object[]{Map.of("sku", sku, "variantAttributes", "{\"size\":\"M\"}")}), s.token());
        assertThat(p.getStatusCode().value()).as(p.getBody()).isEqualTo(200);
        UUID productId = UUID.fromString(data(p).path("id").asText());
        UUID variantId = UUID.fromString(data(call(HttpMethod.GET, "/api/v1/products/mine/" + productId, null, s.token())).path("variants").get(0).path("id").asText());
        ResponseEntity<String> l = call(HttpMethod.POST, "/api/v1/listings", Map.of("variantId", variantId, "mrpPaisa", 50000, "sellingPricePaisa", 45000), s.token());
        assertThat(l.getStatusCode().value()).as(l.getBody()).isEqualTo(200);
        return new Object[]{sku, variantId, UUID.fromString(data(l).path("id").asText())};
    }

    private JsonNode expected(Staff st, SellerCtx s, String sku, int qty) {
        ResponseEntity<String> res = call(HttpMethod.POST, "/api/v1/wms/inbound",
            Map.of("sellerId", s.sellerId(), "consignmentReference", "LR-1", "items", List.of(Map.of("sku", sku, "expectedQty", qty))), st.token());
        assertThat(res.getStatusCode().value()).as(res.getBody()).isEqualTo(200);
        return data(res);
    }

    /** A seller SKU with {@code qty} units received into the staff member's warehouse. */
    private Stocked stocked(Staff st, String company, int qty) {
        SellerCtx s = seller(company);
        Object[] l = listing(s);
        JsonNode grn = expected(st, s, (String) l[0], qty);
        data(call(HttpMethod.POST, "/api/v1/wms/inbound/" + grn.path("id").asText() + "/receive", Map.of("complete", true,
            "items", List.of(Map.of("itemId", grn.path("items").get(0).path("id").asText(), "receivedQty", qty, "damagedQty", 0))), st.token()));
        UUID inventoryId = UUID.fromString(data(call(HttpMethod.GET, "/api/v1/wms/inventory/sku?code=" + l[0], null, st.token())).get(0).path("inventoryId").asText());
        return new Stocked(s, (String) l[0], (UUID) l[1], (UUID) l[2], inventoryId);
    }

    private String bin(Staff st, String aisle) {
        String zoneCode = "Z" + UUID.randomUUID().toString().substring(0, 4).toUpperCase();
        JsonNode zone = data(call(HttpMethod.POST, "/api/v1/wms/zones", Map.of("name", "Zone " + zoneCode, "code", zoneCode, "zoneType", "PICKING"), st.token()));
        ResponseEntity<String> b = call(HttpMethod.POST, "/api/v1/wms/bins", Map.of("zoneId", zone.path("id").asText(), "aisle", aisle + zoneCode,
            "shelf", "S1", "bin", "B1"), st.token());
        assertThat(b.getStatusCode().value()).as(b.getBody()).isEqualTo(200);
        return data(b).path("barcode").asText();
    }

    /** A PAID order item fulfilled from {@code warehouseId}; shipments created as the payment flow does. */
    private OrderItem paidItem(Stocked st, UUID warehouseId, int qty) {
        OrderItem item = orderItem(st, warehouseId, qty, OrderStatus.PAID);
        warehouseShipments.createForOrder(item.getOrder().getId());
        return item;
    }

    private OrderItem orderItem(Stocked st, UUID warehouseId, int qty, OrderStatus status) {
        String phone = nextPhone();
        JsonNode reg = data(call(HttpMethod.POST, "/api/v1/auth/register", Map.of("phone", phone, "email", "b" + phone + "@test.local",
            "name", "Buyer Test", "userType", "CUSTOMER", "password", PW), null));
        Order order = new Order();
        order.setOrderNumber("ORD-" + UUID.randomUUID().toString().substring(0, 8));
        order.setCustomerId(UUID.fromString(reg.path("user").path("id").asText()));
        order.setStatus(status);
        order.setShippingAddressSnapshot("{\"recipientName\":\"Asha\",\"city\":\"Pune\",\"pincode\":\"411001\"}");
        order.setSubtotalPaisa(45000L * qty);
        order.setTaxPaisa(0L);
        order.setShippingPaisa(0L);
        order.setTotalPaisa(45000L * qty);
        order.setIdempotencyKey(UUID.randomUUID());
        order = orders.save(order);
        OrderItem item = new OrderItem();
        item.setOrder(order);
        item.setVariantId(st.variantId());
        item.setSellerId(st.seller().sellerId());
        item.setSellerListingId(st.listingId());
        item.setProductSnapshot("{\"title\":\"Crate\",\"sku\":\"" + st.sku() + "\"}");
        item.setQty(qty);
        item.setUnitPricePaisa(45000L);
        item.setMrpPaisa(50000L);
        item.setTaxPaisa(0L);
        item.setTotalPaisa(45000L * qty);
        item.setStatus(OrderItemStatus.CREATED);
        item.setFulfillmentWarehouseId(warehouseId);
        item = orderItems.save(item);
        return item;
    }

    private static String findShipment(JsonNode page, String orderNumber) {
        for (JsonNode s : page.path("data")) if (orderNumber.equals(s.path("orderNumber").asText())) return s.path("id").asText();
        return null;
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
