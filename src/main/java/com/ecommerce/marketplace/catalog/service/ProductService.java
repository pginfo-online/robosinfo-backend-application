package com.ecommerce.marketplace.catalog.service;

import com.ecommerce.marketplace.catalog.dto.*;
import com.ecommerce.marketplace.catalog.model.*;
import com.ecommerce.marketplace.catalog.repository.*;
import com.ecommerce.marketplace.common.dto.PageResponse;
import com.ecommerce.marketplace.common.exception.BusinessRuleException;
import com.ecommerce.marketplace.common.exception.ResourceNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.ecommerce.marketplace.review.repository.ReviewRepository;

import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class ProductService {

    private final ProductRepository productRepository;
    private final CategoryRepository categoryRepository;
    private final BrandRepository brandRepository;
    private final ProductVariantRepository variantRepository;
    private final ProductImageRepository imageRepository;
    private final SellerListingService sellerListingService;
    private final ReviewRepository reviewRepository;

    @Transactional
    public ProductResponse createProduct(UUID createdBy, boolean privileged, ProductRequest request) {
        if (!categoryRepository.existsById(request.getCategoryId())) {
            throw new ResourceNotFoundException("Category", request.getCategoryId().toString());
        }

        if (request.getBrandId() != null && !brandRepository.existsById(request.getBrandId())) {
            throw new ResourceNotFoundException("Brand", request.getBrandId().toString());
        }

        String slug = request.getSlug() != null ? request.getSlug() : generateSlug(request.getTitle()) + "-" + UUID.randomUUID().toString().substring(0, 8);
        if (productRepository.existsBySlug(slug)) {
            throw new BusinessRuleException("Product slug already exists", "SLUG_ALREADY_EXISTS");
        }

        Product product = Product.builder()
            .title(request.getTitle())
            .slug(slug)
            .description(request.getDescription())
            .categoryId(request.getCategoryId())
            .brandId(request.getBrandId())
            .attributes(request.getAttributes())
            // admin-created products go live; seller products wait for moderation
            .status(privileged ? ProductStatus.APPROVED : ProductStatus.UNDER_REVIEW)
            .createdBy(createdBy)
            .build();

        product = productRepository.save(product);

        if (request.getVariants() != null && !request.getVariants().isEmpty()) {
            for (VariantRequest vr : request.getVariants()) {
                if (variantRepository.existsBySku(vr.getSku())) {
                    throw new BusinessRuleException("SKU already exists: " + vr.getSku(), "SKU_ALREADY_EXISTS");
                }
                ProductVariant variant = ProductVariant.builder()
                    .product(product)
                    .sku(vr.getSku())
                    .variantAttributes(vr.getVariantAttributes())
                    .weightGrams(vr.getWeightGrams())
                    .dimensionsCm(vr.getDimensionsCm())
                    .isActive(true)
                    .build();
                product.getVariants().add(variant);
            }
            product = productRepository.save(product);
        }

        return toProductResponse(product);
    }

    @Transactional
    public ProductResponse updateProduct(UUID userId, boolean privileged, UUID id, ProductRequest request) {
        Product product = findModifiable(userId, privileged, id);

        if (request.getTitle() != null && !request.getTitle().isBlank()) {
            product.setTitle(request.getTitle());
        }
        if (request.getDescription() != null) {
            product.setDescription(request.getDescription());
        }
        if (request.getCategoryId() != null) {
            if (!categoryRepository.existsById(request.getCategoryId())) {
                throw new ResourceNotFoundException("Category", request.getCategoryId().toString());
            }
            product.setCategoryId(request.getCategoryId());
        }
        if (request.getBrandId() != null) {
            if (!brandRepository.existsById(request.getBrandId())) {
                throw new ResourceNotFoundException("Brand", request.getBrandId().toString());
            }
            product.setBrandId(request.getBrandId());
        }
        if (request.getAttributes() != null) {
            product.setAttributes(request.getAttributes());
        }
        if (!privileged && product.getStatus() == ProductStatus.APPROVED) {
            product.setStatus(ProductStatus.UNDER_REVIEW); // seller content changes are re-moderated
        }

        product = productRepository.save(product);
        return toProductResponse(product);
    }

    @Transactional
    public void deleteProduct(UUID userId, boolean privileged, UUID id) {
        Product product = findModifiable(userId, privileged, id);
        product.setStatus(ProductStatus.SUSPENDED);
        productRepository.save(product);
    }


    /** Admins may modify any product; anyone else only products they created (404 otherwise, to avoid leaking existence). */
    private Product findModifiable(UUID userId, boolean privileged, UUID id) {
        Product product = productRepository.findById(id)
            .orElseThrow(() -> new ResourceNotFoundException("Product", id.toString()));
        if (!privileged && !product.getCreatedBy().equals(userId)) {
            throw new ResourceNotFoundException("Product", id.toString());
        }
        return product;
    }

    @Transactional(readOnly = true)
    public ProductResponse getProductById(UUID id) {
        Product product = productRepository.findById(id)
            .orElseThrow(() -> new ResourceNotFoundException("Product", id.toString()));
        return toProductResponse(product);
    }

    @Transactional(readOnly = true)
    public ProductResponse getProductBySlug(String slug) {
        Product product = productRepository.findBySlug(slug)
            .orElseThrow(() -> new ResourceNotFoundException("Product", slug));
        return toProductResponse(product);
    }

    @Transactional(readOnly = true)
    public PageResponse<ProductResponse> getProducts(UUID categoryId, UUID brandId, Pageable pageable) {
        Page<Product> page;
        if (categoryId != null) {
            page = productRepository.findByCategoryIdAndStatus(categoryId, ProductStatus.APPROVED, pageable);
        } else if (brandId != null) {
            page = productRepository.findByBrandIdAndStatus(brandId, ProductStatus.APPROVED, pageable);
        } else {
            page = productRepository.findByStatus(ProductStatus.APPROVED, pageable);
        }

        List<ProductResponse> data = page.getContent().stream()
            .map(this::toProductResponse)
            .collect(Collectors.toList());

        return new PageResponse<>(data, page.getTotalElements(), null, page.hasNext());
    }

    @Transactional(readOnly = true)
    public List<ProductResponse> getRelatedProducts(UUID productId, int limit) {
        Product current = productRepository.findById(productId)
            .orElseThrow(() -> new ResourceNotFoundException("Product", productId.toString()));

        return productRepository.findByCategoryIdAndStatus(current.getCategoryId(), ProductStatus.APPROVED, null).getContent()
            .stream()
            .filter(p -> !p.getId().equals(productId))
            .limit(limit > 0 ? limit : 8)
            .map(this::toProductResponse)
            .collect(Collectors.toList());
    }

    @Transactional(readOnly = true)
    public List<ProductResponse> getFeaturedProducts(int limit) {
        return productRepository.findByStatus(ProductStatus.APPROVED, null).getContent()
            .stream()
            .limit(limit > 0 ? limit : 12)
            .map(this::toProductResponse)
            .collect(Collectors.toList());
    }

    private ProductResponse toProductResponse(Product product) {
        String categoryName = categoryRepository.findById(product.getCategoryId())
            .map(Category::getName).orElse(null);
        String brandName = product.getBrandId() != null
            ? brandRepository.findById(product.getBrandId()).map(Brand::getName).orElse(null)
            : null;

        List<VariantResponse> variants = product.getVariants().stream()
            .map(v -> VariantResponse.builder()
                .id(v.getId())
                .productId(product.getId())
                .sku(v.getSku())
                .variantAttributes(v.getVariantAttributes())
                .weightGrams(v.getWeightGrams())
                .dimensionsCm(v.getDimensionsCm())
                .isActive(v.getIsActive())
                .buyBoxListing(sellerListingService.getBuyBox(v.getId()).orElse(null))
                .build())
            .collect(Collectors.toList());

        List<ProductImage> imageRows = imageRepository.findByProductIdOrderByDisplayOrderAsc(product.getId());
        List<String> imageUrls = imageRows.stream().map(ProductImage::getUrl).collect(Collectors.toList());
        List<ProductImageResponse> images = imageRows.stream()
            .map(img -> ProductImageResponse.builder()
                .id(img.getId()).url(img.getUrl()).variantId(img.getVariantId())
                .isPrimary(img.getIsPrimary()).displayOrder(img.getDisplayOrder()).altText(img.getAltText())
                .build())
            .collect(Collectors.toList());

        Double avgRating = reviewRepository.getAverageRatingByProductId(product.getId());
        Long reviewCount = reviewRepository.countByProductId(product.getId());

        return ProductResponse.builder()
            .id(product.getId())
            .title(product.getTitle())
            .slug(product.getSlug())
            .description(product.getDescription())
            .categoryId(product.getCategoryId())
            .categoryName(categoryName)
            .brandId(product.getBrandId())
            .brandName(brandName)
            .attributes(product.getAttributes())
            .status(product.getStatus())
            .createdBy(product.getCreatedBy())
            .variants(variants)
            .imageUrls(imageUrls)
            .images(images)
            .rejectionReason(product.getRejectionReason())
            .averageRating(avgRating != null ? Math.round(avgRating * 10.0) / 10.0 : 0.0)
            .totalReviews(reviewCount != null ? reviewCount : 0L)
            .createdAt(product.getCreatedAt())
            .build();
    }

    // ─── Seller catalogue management ──────────────────────────────────────

    @Transactional(readOnly = true)
    public PageResponse<ProductResponse> getOwnedProducts(UUID owner, ProductStatus status, String search, Pageable pageable) {
        String q = search == null || search.isBlank() ? null : search.trim();
        Page<Product> page = productRepository.searchOwned(owner, status, q, pageable);
        List<ProductResponse> data = page.getContent().stream().map(this::toProductResponse).collect(Collectors.toList());
        return new PageResponse<>(data, page.getTotalElements(), null, page.hasNext());
    }

    @Transactional(readOnly = true)
    public ProductResponse getOwnedProduct(UUID userId, boolean privileged, UUID id) {
        return toProductResponse(findModifiable(userId, privileged, id));
    }

    @Transactional
    public ProductResponse submitForApproval(UUID userId, boolean privileged, UUID id) {
        Product product = findModifiable(userId, privileged, id);
        if (product.getStatus() != ProductStatus.DRAFT && product.getStatus() != ProductStatus.REJECTED) {
            throw new BusinessRuleException(
                "Only draft or rejected products can be submitted (current: " + product.getStatus() + ")", "INVALID_PRODUCT_STATE");
        }
        if (product.getVariants().isEmpty()) {
            throw new BusinessRuleException("Add at least one variant before submitting", "VARIANT_REQUIRED");
        }
        product.setStatus(ProductStatus.UNDER_REVIEW);
        product.setRejectionReason(null);
        return toProductResponse(productRepository.save(product));
    }

    @Transactional
    public ProductResponse addVariant(UUID userId, boolean privileged, UUID productId, VariantRequest vr) {
        Product product = findModifiable(userId, privileged, productId);
        assertNotSuspended(product);
        String sku = vr.getSku().trim();
        if (variantRepository.existsBySku(sku)) {
            throw new BusinessRuleException("SKU already exists: " + sku, "SKU_ALREADY_EXISTS");
        }
        product.getVariants().add(ProductVariant.builder()
            .product(product)
            .sku(sku)
            .variantAttributes(vr.getVariantAttributes())
            .weightGrams(vr.getWeightGrams())
            .dimensionsCm(vr.getDimensionsCm())
            .isActive(true)
            .build());
        return toProductResponse(productRepository.save(product));
    }

    @Transactional
    public ProductResponse updateVariant(UUID userId, boolean privileged, UUID productId, UUID variantId, UpdateVariantRequest req) {
        Product product = findModifiable(userId, privileged, productId);
        assertNotSuspended(product);
        ProductVariant variant = product.getVariants().stream()
            .filter(v -> v.getId().equals(variantId)).findFirst()
            .orElseThrow(() -> new ResourceNotFoundException("Variant", variantId.toString()));
        if (req.getVariantAttributes() != null && !req.getVariantAttributes().isBlank()) variant.setVariantAttributes(req.getVariantAttributes());
        if (req.getWeightGrams() != null) variant.setWeightGrams(req.getWeightGrams());
        if (req.getDimensionsCm() != null) variant.setDimensionsCm(req.getDimensionsCm().isBlank() ? null : req.getDimensionsCm());
        if (req.getIsActive() != null) variant.setIsActive(req.getIsActive());
        return toProductResponse(productRepository.save(product));
    }

    @Transactional
    public ProductResponse addImage(UUID userId, boolean privileged, UUID productId, ProductImageRequest req) {
        Product product = findModifiable(userId, privileged, productId);
        assertNotSuspended(product);
        if (req.getVariantId() != null && product.getVariants().stream().noneMatch(v -> v.getId().equals(req.getVariantId()))) {
            throw new ResourceNotFoundException("Variant", req.getVariantId().toString());
        }
        List<ProductImage> existing = imageRepository.findByProductIdOrderByDisplayOrderAsc(productId);
        if (existing.size() >= 12) {
            throw new BusinessRuleException("A product can have at most 12 images", "TOO_MANY_IMAGES");
        }
        boolean primary = existing.isEmpty() || Boolean.TRUE.equals(req.getIsPrimary());
        if (primary) {
            existing.forEach(img -> img.setIsPrimary(false));
            imageRepository.saveAll(existing);
        }
        imageRepository.save(ProductImage.builder()
            .product(product)
            .variantId(req.getVariantId())
            .url(req.getUrl())
            .altText(req.getAltText())
            .isPrimary(primary)
            .displayOrder(existing.stream().mapToInt(ProductImage::getDisplayOrder).max().orElse(-1) + 1)
            .build());
        return toProductResponse(product);
    }

    @Transactional
    public ProductResponse deleteImage(UUID userId, boolean privileged, UUID productId, UUID imageId) {
        Product product = findModifiable(userId, privileged, productId);
        ProductImage image = imageRepository.findById(imageId)
            .filter(img -> img.getProduct().getId().equals(productId))
            .orElseThrow(() -> new ResourceNotFoundException("Image", imageId.toString()));
        imageRepository.delete(image);
        if (Boolean.TRUE.equals(image.getIsPrimary())) {
            imageRepository.findByProductIdOrderByDisplayOrderAsc(productId).stream()
                .filter(img -> !img.getId().equals(imageId)).findFirst()
                .ifPresent(next -> { next.setIsPrimary(true); imageRepository.save(next); });
        }
        return toProductResponse(product);
    }

    private static void assertNotSuspended(Product product) {
        if (product.getStatus() == ProductStatus.SUSPENDED) {
            throw new BusinessRuleException("Suspended products cannot be changed", "PRODUCT_SUSPENDED");
        }
    }

    private String generateSlug(String input) {
        return input.toLowerCase().replaceAll("[^a-z0-9]+", "-").replaceAll("(^-|-$)", "");
    }
}
