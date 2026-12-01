package com.ecommerce.marketplace.seller.security;

import jakarta.annotation.PostConstruct;
import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;

/**
 * AES-256-GCM encryption for seller bank account numbers at rest.
 *
 * Key: {@code app.security.bank-encryption-key} (env BANK_ENCRYPTION_KEY, base64 of 32 bytes).
 * If unset, a key is derived from the JWT secret and a warning is logged. Decryption tries the
 * configured key and then the derived one, so setting BANK_ENCRYPTION_KEY later does not strand
 * rows written with the fallback (they are re-encrypted with the new key on startup).
 *
 * Stored format: {@code enc:v1:<base64(iv || ciphertext+tag)>}. Values without the prefix are
 * legacy plaintext and are encrypted in place by {@link #run} at startup.
 */
@Slf4j
@Component
public class BankNumberCrypto implements ApplicationRunner {

    static final String PREFIX = "enc:v1:";
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final SecureRandom RANDOM = new SecureRandom();

    private static volatile SecretKeySpec primaryKey;
    private static volatile List<SecretKeySpec> decryptKeys = List.of();

    @Value("${app.security.bank-encryption-key:${BANK_ENCRYPTION_KEY:}}")
    private String configuredKey;

    @Value("${app.jwt.secret:}")
    private String jwtSecret;

    private final JdbcTemplate jdbc;

    public BankNumberCrypto(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @PostConstruct
    void init() {
        List<SecretKeySpec> keys = new ArrayList<>();
        if (configuredKey != null && !configuredKey.isBlank()) {
            byte[] raw = Base64.getDecoder().decode(configuredKey.trim());
            if (raw.length != 32) {
                throw new IllegalStateException("BANK_ENCRYPTION_KEY must be base64 of exactly 32 bytes");
            }
            keys.add(new SecretKeySpec(raw, "AES"));
        } else {
            log.warn("BANK_ENCRYPTION_KEY is not set; deriving the bank-number encryption key from the JWT secret. "
                + "Set a dedicated key in production.");
        }
        if (jwtSecret != null && !jwtSecret.isBlank()) {
            keys.add(derive(jwtSecret));
        }
        if (keys.isEmpty()) {
            throw new IllegalStateException("No key material for bank-number encryption");
        }
        primaryKey = keys.get(0);
        decryptKeys = List.copyOf(keys);
    }

    /** Encrypts legacy plaintext rows and rows still under a non-primary key. Idempotent. */
    @Override
    public void run(ApplicationArguments args) {
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, account_number_encrypted FROM seller_schema.seller_bank_accounts");
            int updated = 0;
            for (Map<String, Object> row : rows) {
                String stored = (String) row.get("account_number_encrypted");
                if (stored == null) continue;
                String plain = decrypt(stored);
                if (stored.startsWith(PREFIX) && encryptedWithPrimary(stored)) continue;
                jdbc.update("UPDATE seller_schema.seller_bank_accounts SET account_number_encrypted = ? WHERE id = ?",
                    encrypt(plain), row.get("id"));
                updated++;
            }
            if (updated > 0) log.info("Encrypted {} seller bank account number(s) at rest", updated);
        } catch (RuntimeException e) {
            log.error("Bank account number encryption pass failed: {}", e.getMessage());
        }
    }

    public static String encrypt(String plain) {
        if (plain == null) return null;
        try {
            byte[] iv = new byte[IV_BYTES];
            RANDOM.nextBytes(iv);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, requireKey(), new GCMParameterSpec(TAG_BITS, iv));
            byte[] ct = c.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            byte[] out = new byte[iv.length + ct.length];
            System.arraycopy(iv, 0, out, 0, iv.length);
            System.arraycopy(ct, 0, out, iv.length, ct.length);
            return PREFIX + Base64.getEncoder().encodeToString(out);
        } catch (Exception e) {
            throw new IllegalStateException("Bank number encryption failed", e);
        }
    }

    public static String decrypt(String stored) {
        if (stored == null || !stored.startsWith(PREFIX)) return stored; // legacy plaintext
        byte[] in = Base64.getDecoder().decode(stored.substring(PREFIX.length()));
        for (SecretKeySpec key : decryptKeys) {
            try {
                Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
                c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, in, 0, IV_BYTES));
                return new String(c.doFinal(in, IV_BYTES, in.length - IV_BYTES), StandardCharsets.UTF_8);
            } catch (Exception ignored) {
                // try next key
            }
        }
        throw new IllegalStateException("Bank number could not be decrypted with any configured key");
    }

    private static boolean encryptedWithPrimary(String stored) {
        byte[] in = Base64.getDecoder().decode(stored.substring(PREFIX.length()));
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, requireKey(), new GCMParameterSpec(TAG_BITS, in, 0, IV_BYTES));
            c.doFinal(in, IV_BYTES, in.length - IV_BYTES);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static SecretKeySpec requireKey() {
        SecretKeySpec k = primaryKey;
        if (k == null) throw new IllegalStateException("Bank number encryption is not initialised");
        return k;
    }

    private static SecretKeySpec derive(String secret) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(("bank-number-v1:" + secret).getBytes(StandardCharsets.UTF_8));
            return new SecretKeySpec(digest, "AES");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** JPA converter: entity holds plaintext, the column holds ciphertext. */
    @Converter
    public static class JpaConverter implements AttributeConverter<String, String> {
        @Override
        public String convertToDatabaseColumn(String attribute) {
            return attribute == null || attribute.startsWith(PREFIX) ? attribute : encrypt(attribute);
        }

        @Override
        public String convertToEntityAttribute(String dbData) {
            return decrypt(dbData);
        }
    }
}
