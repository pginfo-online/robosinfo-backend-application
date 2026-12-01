package com.ecommerce.marketplace.common.security;

import com.ecommerce.marketplace.common.exception.BusinessRuleException;
import org.springframework.web.multipart.MultipartFile;

import java.util.Locale;
import java.util.Set;

/**
 * Validates uploaded files and folder names to prevent unsafe file types (e.g. HTML/JS/SVG XSS)
 * and directory traversal attacks.
 */
public final class FileUploadValidator {

    private static final Set<String> ALLOWED_IMAGE_EXTENSIONS = Set.of("jpg", "jpeg", "png", "webp", "gif");
    private static final Set<String> ALLOWED_IMAGE_MIMES = Set.of(
        "image/jpeg", "image/jpg", "image/png", "image/webp", "image/gif"
    );

    private static final Set<String> ALLOWED_DOCUMENT_EXTENSIONS = Set.of("jpg", "jpeg", "png", "webp", "pdf");
    private static final Set<String> ALLOWED_DOCUMENT_MIMES = Set.of(
        "image/jpeg", "image/jpg", "image/png", "image/webp", "application/pdf"
    );

    private static final Set<String> ALLOWED_FOLDERS = Set.of(
        "products", "categories", "brands", "banners", "sellers", "documents",
        "returns", "reviews" // customer photos for return requests and reviews (images only)
    );

    private FileUploadValidator() {}

    public static String sanitizeFolder(String folder) {
        if (folder == null || folder.isBlank()) {
            return "products";
        }
        String normalized = folder.trim().toLowerCase(Locale.ROOT);
        if (!ALLOWED_FOLDERS.contains(normalized)) {
            throw new BusinessRuleException("Invalid upload folder", "INVALID_UPLOAD_FOLDER");
        }
        return normalized;
    }

    public static String validateImage(MultipartFile file) {
        return validate(file, ALLOWED_IMAGE_EXTENSIONS, ALLOWED_IMAGE_MIMES, "Only JPG, PNG, WEBP, or GIF images are allowed");
    }

    public static String validateImageOrDocument(MultipartFile file) {
        return validate(file, ALLOWED_DOCUMENT_EXTENSIONS, ALLOWED_DOCUMENT_MIMES, "Only JPG, PNG, WEBP, or PDF files are allowed");
    }

    private static String validate(MultipartFile file, Set<String> allowedExts, Set<String> allowedMimes, String errorMsg) {
        if (file == null || file.isEmpty()) {
            throw new BusinessRuleException("Cannot upload empty file", "EMPTY_FILE");
        }

        String originalFilename = file.getOriginalFilename() != null ? file.getOriginalFilename() : "";
        if (originalFilename.contains("..") || originalFilename.contains("/") || originalFilename.contains("\\")) {
            throw new BusinessRuleException("Invalid file name", "INVALID_FILENAME");
        }

        int dotIdx = originalFilename.lastIndexOf('.');
        String extension = dotIdx > 0 ? originalFilename.substring(dotIdx + 1).toLowerCase(Locale.ROOT) : "";
        if (!allowedExts.contains(extension)) {
            throw new BusinessRuleException(errorMsg, "INVALID_FILE_TYPE");
        }

        String contentType = file.getContentType() != null ? file.getContentType().toLowerCase(Locale.ROOT) : "";
        if (!contentType.isBlank() && !allowedMimes.contains(contentType)) {
            throw new BusinessRuleException(errorMsg, "INVALID_CONTENT_TYPE");
        }

        return extension;
    }
}
