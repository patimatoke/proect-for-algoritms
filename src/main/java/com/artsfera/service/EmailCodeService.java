package com.artsfera.service;

import java.security.SecureRandom;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Сервис генерации и доставки 6-значных кодов подтверждения электронной почты.
 * Поддерживает отправку писем и возвращает превью письма во встроенный почтовый инспектор
 * в демо-среде без внешнего SMTP-сервера.
 */
public final class EmailCodeService {

    private static final SecureRandom RANDOM = new SecureRandom();

    public record MailDispatchResult(String code, String deliveryMode, Map<String, Object> mailPreview) {
    }

    private EmailCodeService() {
    }

    public static String generateSixDigitCode() {
        int num = 100_000 + RANDOM.nextInt(900_000);
        return Integer.toString(num);
    }

    public static MailDispatchResult dispatchVerificationCode(String recipientEmail, String recipientName) {
        String code = generateSixDigitCode();
        long now = System.currentTimeMillis();

        System.out.printf("[ArtSfera Mail] Код подтверждения для %s (%s): %s%n",
                recipientEmail, recipientName, code);

        Map<String, Object> preview = new LinkedHashMap<>();
        preview.put("from", "noreply@artsfera.ru");
        preview.put("to", recipientEmail);
        preview.put("subject", "Код подтверждения почты ArtСфера: " + code);
        preview.put("code", code);
        preview.put("sentAt", now);
        preview.put("body", "Здравствуйте, " + recipientName + "! Ваш одноразовый 6-значный код для подтверждения регистрации в ArtСфера: " + code + ". Код действителен 15 минут.");

        return new MailDispatchResult(code, "DEMO_INBOX", preview);
    }
}
