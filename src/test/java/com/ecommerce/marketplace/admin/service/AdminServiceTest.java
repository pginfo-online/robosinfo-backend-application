package com.ecommerce.marketplace.admin.service;

import com.ecommerce.marketplace.admin.dto.AdminMetricsOverviewResponse;
import com.ecommerce.marketplace.audit.repository.AuditLogRepository;
import com.ecommerce.marketplace.audit.service.AuditLogService;
import com.ecommerce.marketplace.catalog.model.ProductStatus;
import com.ecommerce.marketplace.catalog.repository.ProductRepository;
import com.ecommerce.marketplace.catalog.repository.SellerListingRepository;
import com.ecommerce.marketplace.catalog.service.ProductService;
import com.ecommerce.marketplace.delivery.repository.ShipmentRepository;
import com.ecommerce.marketplace.delivery.service.ShipmentService;
import com.ecommerce.marketplace.finance.repository.LedgerEntryRepository;
import com.ecommerce.marketplace.identity.model.User;
import com.ecommerce.marketplace.identity.model.UserType;
import com.ecommerce.marketplace.identity.repository.UserAddressRepository;
import com.ecommerce.marketplace.identity.repository.UserRepository;
import com.ecommerce.marketplace.inventory.repository.InventoryRepository;
import com.ecommerce.marketplace.order.model.OrderStatus;
import com.ecommerce.marketplace.order.repository.OrderRepository;
import com.ecommerce.marketplace.order.service.OrderService;
import com.ecommerce.marketplace.payment.model.PaymentStatus;
import com.ecommerce.marketplace.payment.model.RefundStatus;
import com.ecommerce.marketplace.payment.repository.PaymentIntentRepository;
import com.ecommerce.marketplace.payment.repository.RefundRepository;
import com.ecommerce.marketplace.returns.repository.ReturnRequestRepository;
import com.ecommerce.marketplace.seller.dto.SellerProfileResponse;
import com.ecommerce.marketplace.seller.model.DocumentStatus;
import com.ecommerce.marketplace.seller.model.Seller;
import com.ecommerce.marketplace.seller.model.SellerDocument;
import com.ecommerce.marketplace.seller.model.SellerStatus;
import com.ecommerce.marketplace.seller.repository.SellerDocumentRepository;
import com.ecommerce.marketplace.seller.repository.SellerRepository;
import com.ecommerce.marketplace.seller.service.SellerService;
import com.ecommerce.marketplace.support.model.TicketStatus;
import com.ecommerce.marketplace.support.repository.SupportTicketRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AdminServiceTest {

    @Mock private SellerRepository sellerRepository;
    @Mock private SellerDocumentRepository documentRepository;
    @Mock private UserRepository userRepository;
    @Mock private UserAddressRepository addressRepository;
    @Mock private ProductRepository productRepository;
    @Mock private SellerListingRepository listingRepository;
    @Mock private ProductService productService;
    @Mock private SellerService sellerService;
    @Mock private OrderRepository orderRepository;
    @Mock private OrderService orderService;
    @Mock private SupportTicketRepository ticketRepository;
    @Mock private ReturnRequestRepository returnRequestRepository;
    @Mock private LedgerEntryRepository ledgerEntryRepository;
    @Mock private PaymentIntentRepository paymentIntentRepository;
    @Mock private RefundRepository refundRepository;
    @Mock private InventoryRepository inventoryRepository;
    @Mock private ShipmentRepository shipmentRepository;
    @Mock private ShipmentService shipmentService;
    @Mock private AuditLogRepository auditLogRepository;
    @Mock private AuditLogService auditLogService;
    @Mock private ObjectMapper objectMapper;

    @InjectMocks
    private AdminService adminService;

    private UUID adminId;
    private UUID sellerId;
    private UUID userId;
    private Seller seller;
    private User user;

    @BeforeEach
    void setUp() {
        adminId = UUID.randomUUID();
        sellerId = UUID.randomUUID();
        userId = UUID.randomUUID();

        user = User.builder()
                .id(userId)
                .email("seller@marketplace.com")
                .roles(new java.util.HashSet<>())
                .build();

        seller = Seller.builder()
                .id(sellerId)
                .userId(userId)
                .businessName("Acme Retailers")
                .status(SellerStatus.UNDER_REVIEW)
                .build();
    }

    @Test
    @DisplayName("Should approve seller and assign ROLE_SELLER")
    void testApproveSeller() {
        when(sellerRepository.findById(sellerId)).thenReturn(Optional.of(seller));
        when(sellerRepository.save(any(Seller.class))).thenAnswer(i -> i.getArgument(0));
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));
        when(sellerService.getSellerById(sellerId)).thenReturn(SellerProfileResponse.builder()
                .id(sellerId)
                .businessName("Acme Retailers")
                .status(SellerStatus.VERIFIED)
                .build());

        SellerProfileResponse response = adminService.approveSeller(adminId, sellerId);

        assertNotNull(response);
        assertEquals(SellerStatus.VERIFIED, seller.getStatus());
        assertEquals(1, user.getRoles().size());
        assertEquals("ROLE_SELLER", user.getRoles().iterator().next().getRole());
        verify(sellerRepository).save(seller);
        verify(userRepository).save(user);
        verify(auditLogService).record(eq(adminId), anyString(), eq("APPROVE_SELLER"), eq("SELLER"), eq(sellerId), any(), any(), any());
    }

    @Test
    @DisplayName("Should verify seller document status")
    void testVerifySellerDocument() {
        UUID docId = UUID.randomUUID();
        SellerDocument doc = SellerDocument.builder()
                .id(docId)
                .sellerId(sellerId)
                .status(DocumentStatus.PENDING)
                .build();

        when(documentRepository.findById(docId)).thenReturn(Optional.of(doc));
        when(documentRepository.save(any(SellerDocument.class))).thenAnswer(i -> i.getArgument(0));

        adminService.verifySellerDocument(adminId, docId, true, null);

        assertEquals(DocumentStatus.APPROVED, doc.getStatus());
        assertEquals(adminId, doc.getVerifiedBy());
        assertNotNull(doc.getVerifiedAt());
        verify(documentRepository).save(doc);
    }

    @Test
    @DisplayName("Should aggregate platform GMV and operational metrics via DB aggregates")
    void testPlatformMetrics() {
        when(orderRepository.sumTotalPaisaByStatusIn(any(Collection.class))).thenReturn(400000L);
        when(orderRepository.count()).thenReturn(3L);
        when(orderRepository.countGroupedByStatus()).thenReturn(List.of(
                new Object[]{OrderStatus.DELIVERED, 1L},
                new Object[]{OrderStatus.PAID, 1L},
                new Object[]{OrderStatus.CANCELLED, 1L}
        ));
        when(sellerRepository.count()).thenReturn(2L);
        when(sellerRepository.countByStatus(SellerStatus.VERIFIED)).thenReturn(1L);
        when(sellerRepository.countByStatusIn(any(Collection.class))).thenReturn(1L);
        when(productRepository.count()).thenReturn(2L);
        when(productRepository.countByStatus(ProductStatus.APPROVED)).thenReturn(1L);
        when(productRepository.countByStatusIn(any(Collection.class))).thenReturn(1L);
        when(userRepository.countByUserType(UserType.CUSTOMER)).thenReturn(100L);
        when(ticketRepository.countByStatus(TicketStatus.OPEN)).thenReturn(0L);
        when(ticketRepository.countByIsEscalatedTrue()).thenReturn(0L);
        when(returnRequestRepository.count()).thenReturn(5L);
        when(paymentIntentRepository.countByStatus(any())).thenReturn(0L);
        when(paymentIntentRepository.sumAmountPaisaByStatus(PaymentStatus.CAPTURED)).thenReturn(400000L);
        when(refundRepository.count()).thenReturn(0L);
        when(refundRepository.sumAmountPaisaByStatus(RefundStatus.PROCESSED)).thenReturn(0L);
        when(inventoryRepository.countLowStock()).thenReturn(3L);
        when(inventoryRepository.countOutOfStock()).thenReturn(1L);
        when(orderRepository.findAll(any(Pageable.class))).thenReturn(new PageImpl<>(List.of()));
        when(auditLogRepository.findAll(any(Pageable.class))).thenReturn(new PageImpl<>(List.of()));

        AdminMetricsOverviewResponse metrics = adminService.getPlatformMetrics();

        assertNotNull(metrics);
        assertEquals(400000L, metrics.getGmvPaisa());
        assertEquals(3L, metrics.getTotalOrders());
        assertEquals(2L, metrics.getTotalSellers());
        assertEquals(1L, metrics.getVerifiedSellers());
        assertEquals(1L, metrics.getPendingSellers());
        assertEquals(2L, metrics.getTotalProducts());
        assertEquals(1L, metrics.getApprovedProducts());
        assertEquals(100L, metrics.getTotalCustomers());
        assertEquals(5L, metrics.getTotalReturns());
        assertEquals(3L, metrics.getLowStockCount());
        assertEquals(1L, metrics.getOutOfStockCount());
    }
}
