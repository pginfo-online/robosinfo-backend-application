package com.ecommerce.marketplace.catalog.controller;

import com.ecommerce.marketplace.catalog.dto.ProductRequest;
import com.ecommerce.marketplace.catalog.dto.ProductResponse;
import com.ecommerce.marketplace.catalog.service.ProductService;
import com.ecommerce.marketplace.common.dto.ApiResponse;
import com.ecommerce.marketplace.common.dto.PageResponse;
import com.ecommerce.marketplace.identity.security.UserPrincipal;
import com.ecommerce.marketplace.seller.security.CurrentSellerService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/products")
@RequiredArgsConstructor
@Tag(name = "Product Catalog", description = "Endpoints for browsing, searching, and creating products")
public class ProductController {

    private final ProductService productService;
    private final CurrentSellerService currentSellerService;

    @GetMapping
    @Operation(summary = "Browse products with category/brand filtering and pagination")
    public ResponseEntity<ApiResponse<PageResponse<ProductResponse>>> getProducts(
            @RequestParam(required = false) UUID categoryId,
            @RequestParam(required = false) UUID brandId,
            @PageableDefault(size = 20) Pageable pageable) {
        PageResponse<ProductResponse> products = productService.getProducts(categoryId, brandId, pageable);
        return ResponseEntity.ok(ApiResponse.success(products));
    }

    @GetMapping("/{id}")
    @Operation(summary = "Get product details by ID (including variants and Buy Box pricing)")
    public ResponseEntity<ApiResponse<ProductResponse>> getProductById(@AuthenticationPrincipal UserPrincipal principal,
                                                                       @PathVariable UUID id) {
        ProductResponse product = visibleTo(principal, productService.getProductById(id));
        return ResponseEntity.ok(ApiResponse.success(product));
    }

    @GetMapping("/featured")
    @Operation(summary = "Get featured products for homepage showcase")
    public ResponseEntity<ApiResponse<java.util.List<ProductResponse>>> getFeaturedProducts(
            @RequestParam(required = false, defaultValue = "12") int limit) {
        java.util.List<ProductResponse> products = productService.getFeaturedProducts(limit);
        return ResponseEntity.ok(ApiResponse.success(products));
    }

    @GetMapping("/{id}/related")
    @Operation(summary = "Get related products in same category")
    public ResponseEntity<ApiResponse<java.util.List<ProductResponse>>> getRelatedProducts(
            @PathVariable UUID id,
            @RequestParam(required = false, defaultValue = "8") int limit) {
        java.util.List<ProductResponse> products = productService.getRelatedProducts(id, limit);
        return ResponseEntity.ok(ApiResponse.success(products));
    }

    @GetMapping("/slug/{slug}")
    @Operation(summary = "Get product details by URL slug")
    public ResponseEntity<ApiResponse<ProductResponse>> getProductBySlug(@AuthenticationPrincipal UserPrincipal principal,
                                                                         @PathVariable String slug) {
        ProductResponse product = visibleTo(principal, productService.getProductBySlug(slug));
        return ResponseEntity.ok(ApiResponse.success(product));
    }

    /** Only APPROVED products are public; admins and the product's creator can still open drafts/rejected ones. */
    private ProductResponse visibleTo(UserPrincipal principal, ProductResponse product) {
        if (product.getStatus() == com.ecommerce.marketplace.catalog.model.ProductStatus.APPROVED) return product;
        boolean allowed = principal != null
            && (CurrentSellerService.isAdmin(principal) || principal.getId().equals(product.getCreatedBy()));
        if (!allowed) {
            throw new com.ecommerce.marketplace.common.exception.ResourceNotFoundException("Product", product.getId().toString());
        }
        return product;
    }

    @PostMapping
    @PreAuthorize("hasAnyRole('SELLER', 'ADMIN', 'SUPER_ADMIN')")
    @Operation(summary = "Create a new product with variants (Sellers & Admins)")
    public ResponseEntity<ApiResponse<ProductResponse>> createProduct(
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody ProductRequest request) {
        ProductResponse response = productService.createProduct(principal.getId(), guardWrite(principal), request);
        return ResponseEntity.ok(ApiResponse.success("Product created", response));
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAnyRole('SELLER', 'ADMIN', 'SUPER_ADMIN')")
    @Operation(summary = "Update an existing product (Sellers & Admins)")
    public ResponseEntity<ApiResponse<ProductResponse>> updateProduct(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable UUID id,
            @Valid @RequestBody ProductRequest request) {
        ProductResponse response = productService.updateProduct(principal.getId(), guardWrite(principal), id, request);
        return ResponseEntity.ok(ApiResponse.success("Product updated", response));
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasAnyRole('SELLER', 'ADMIN', 'SUPER_ADMIN')")
    @Operation(summary = "Archive/deactivate a product (Sellers & Admins)")
    public ResponseEntity<ApiResponse<Void>> deleteProduct(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable UUID id) {
        productService.deleteProduct(principal.getId(), guardWrite(principal), id);
        return ResponseEntity.ok(ApiResponse.success("Product deleted successfully", null));
    }

    /** Returns true for admins. Sellers must be VERIFIED to write catalog data. */
    private boolean guardWrite(UserPrincipal principal) {
        if (CurrentSellerService.isAdmin(principal)) return true;
        currentSellerService.requireActive(principal);
        return false;
    }

    // ─── Seller catalogue ─────────────────────────────────────────────────

    @GetMapping("/mine")
    @PreAuthorize("hasRole('SELLER')")
    @Operation(summary = "Products created by the current seller (any status)")
    public ResponseEntity<ApiResponse<PageResponse<ProductResponse>>> myProducts(
            @AuthenticationPrincipal UserPrincipal principal,
            @RequestParam(required = false) com.ecommerce.marketplace.catalog.model.ProductStatus status,
            @RequestParam(required = false) String search,
            @org.springframework.data.web.PageableDefault(size = 20, sort = "createdAt",
                direction = org.springframework.data.domain.Sort.Direction.DESC) Pageable pageable) {
        currentSellerService.require(principal);
        return ResponseEntity.ok(ApiResponse.success(productService.getOwnedProducts(principal.getId(), status, search, pageable)));
    }

    @GetMapping("/mine/{id}")
    @PreAuthorize("hasRole('SELLER')")
    @Operation(summary = "One of the current seller's products (any status)")
    public ResponseEntity<ApiResponse<ProductResponse>> myProduct(
            @AuthenticationPrincipal UserPrincipal principal, @PathVariable UUID id) {
        currentSellerService.require(principal);
        return ResponseEntity.ok(ApiResponse.success(productService.getOwnedProduct(principal.getId(), false, id)));
    }

    @PostMapping("/{id}/submit")
    @PreAuthorize("hasAnyRole('SELLER', 'ADMIN', 'SUPER_ADMIN')")
    @Operation(summary = "Submit a draft or rejected product for approval")
    public ResponseEntity<ApiResponse<ProductResponse>> submit(
            @AuthenticationPrincipal UserPrincipal principal, @PathVariable UUID id) {
        return ResponseEntity.ok(ApiResponse.success("Submitted for approval",
            productService.submitForApproval(principal.getId(), guardWrite(principal), id)));
    }

    @PostMapping("/{id}/variants")
    @PreAuthorize("hasAnyRole('SELLER', 'ADMIN', 'SUPER_ADMIN')")
    @Operation(summary = "Add a variant (SKU) to a product")
    public ResponseEntity<ApiResponse<ProductResponse>> addVariant(
            @AuthenticationPrincipal UserPrincipal principal, @PathVariable UUID id,
            @Valid @RequestBody com.ecommerce.marketplace.catalog.dto.VariantRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Variant added",
            productService.addVariant(principal.getId(), guardWrite(principal), id, request)));
    }

    @PutMapping("/{id}/variants/{variantId}")
    @PreAuthorize("hasAnyRole('SELLER', 'ADMIN', 'SUPER_ADMIN')")
    @Operation(summary = "Update a variant")
    public ResponseEntity<ApiResponse<ProductResponse>> updateVariant(
            @AuthenticationPrincipal UserPrincipal principal, @PathVariable UUID id, @PathVariable UUID variantId,
            @Valid @RequestBody com.ecommerce.marketplace.catalog.dto.UpdateVariantRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Variant updated",
            productService.updateVariant(principal.getId(), guardWrite(principal), id, variantId, request)));
    }

    @PostMapping("/{id}/images")
    @PreAuthorize("hasAnyRole('SELLER', 'ADMIN', 'SUPER_ADMIN')")
    @Operation(summary = "Attach an uploaded image to a product")
    public ResponseEntity<ApiResponse<ProductResponse>> addImage(
            @AuthenticationPrincipal UserPrincipal principal, @PathVariable UUID id,
            @Valid @RequestBody com.ecommerce.marketplace.catalog.dto.ProductImageRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Image added",
            productService.addImage(principal.getId(), guardWrite(principal), id, request)));
    }

    @DeleteMapping("/{id}/images/{imageId}")
    @PreAuthorize("hasAnyRole('SELLER', 'ADMIN', 'SUPER_ADMIN')")
    @Operation(summary = "Remove a product image")
    public ResponseEntity<ApiResponse<ProductResponse>> deleteImage(
            @AuthenticationPrincipal UserPrincipal principal, @PathVariable UUID id, @PathVariable UUID imageId) {
        return ResponseEntity.ok(ApiResponse.success("Image removed",
            productService.deleteImage(principal.getId(), guardWrite(principal), id, imageId)));
    }
}
