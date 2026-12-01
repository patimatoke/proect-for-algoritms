package com.artsfera.algorithms;

import javax.crypto.Mac;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * Криптографический модуль безопасности:
 * 1) Солёное хеширование паролей по алгоритму PBKDF2WithHmacSHA256 (65 536 итераций)
 * 2) Сравнение хешей за константное время (защита от timing-атак)
 * 3) Безсессионные токены авторизации, подписанные HMAC-SHA256
 */
public final class SecurityCrypto {

    private static final int SALT_BYTES = 16;
    private static final int PBKDF2_ITERATIONS = 65_536;
    private static final int KEY_LENGTH_BITS = 256;
    private static final long TOKEN_TTL_MS = 7L * 24 * 60 * 60 * 1000; // 7 дней
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final byte[] HMAC_SECRET = loadHmacSecret();

    private static byte[] loadHmacSecret() {
        String configured = System.getenv("ARTSFERA_SECRET");
        boolean production = "production".equalsIgnoreCase(System.getenv().getOrDefault("ARTSFERA_ENV", "development"));
        if (production && (configured == null || configured.length() < 32
                || configured.startsWith("REPLACE_WITH_"))) {
            throw new IllegalStateException("В production задайте ARTSFERA_SECRET длиной не менее 32 символов");
        }
        if (configured == null || configured.isBlank()) {
            configured = "artsfera-java21-escrow-hmac-secret-key-2026";
        }
        return configured.getBytes(StandardCharsets.UTF_8);
    }

    private SecurityCrypto() {
    }

    public static String generateSalt() {
        byte[] salt = new byte[SALT_BYTES];
        RANDOM.nextBytes(salt);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(salt);
    }

    public static String hashPassword(String password, String saltBase64) {
        try {
            byte[] salt = Base64.getUrlDecoder().decode(saltBase64);
            PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, PBKDF2_ITERATIONS, KEY_LENGTH_BITS);
            SecretKeyFactory skf = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
            byte[] hash = skf.generateSecret(spec).getEncoded();
            return Base64.getUrlEncoder().withoutPadding().encodeToString(hash);
        } catch (Exception e) {
            throw new IllegalStateException("Ошибка хеширования пароля", e);
        }
    }

    public static boolean verifyPassword(String password, String saltBase64, String expectedHashBase64) {
        if (password == null || saltBase64 == null || expectedHashBase64 == null) {
            return false;
        }
        String computed = hashPassword(password, saltBase64);
        return MessageDigest.isEqual(
                computed.getBytes(StandardCharsets.UTF_8),
                expectedHashBase64.getBytes(StandardCharsets.UTF_8)
        );
    }

    public static String issueToken(String userId, String role) {
        long expiresAt = System.currentTimeMillis() + TOKEN_TTL_MS;
        String payload = userId + "|" + role + "|" + expiresAt;
        String encodedPayload = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(payload.getBytes(StandardCharsets.UTF_8));
        String signature = signHmac(encodedPayload);
        return encodedPayload + "." + signature;
    }

    public static String verifyTokenAndGetUserId(String token) {
        if (token == null || token.isBlank()) return null;
        int dot = token.indexOf('.');
        if (dot <= 0 || dot >= token.length() - 1) return null;

        String encodedPayload = token.substring(0, dot);
        String signature = token.substring(dot + 1);
        String expectedSignature = signHmac(encodedPayload);

        if (!MessageDigest.isEqual(
                signature.getBytes(StandardCharsets.UTF_8),
                expectedSignature.getBytes(StandardCharsets.UTF_8))) {
            return null;
        }

        try {
            String payload = new String(Base64.getUrlDecoder().decode(encodedPayload), StandardCharsets.UTF_8);
            String[] parts = payload.split("\\|");
            if (parts.length != 3) return null;
            long expiresAt = Long.parseLong(parts[2]);
            if (System.currentTimeMillis() > expiresAt) {
                return null;
            }
            return parts[0];
        } catch (Exception e) {
            return null;
        }
    }

    private static String signHmac(String message) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(HMAC_SECRET, "HmacSHA256"));
            byte[] sig = mac.doFinal(message.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(sig);
        } catch (Exception e) {
            throw new IllegalStateException("Ошибка подписи HMAC", e);
        }
    }
}
