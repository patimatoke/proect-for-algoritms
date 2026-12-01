package com.artsfera.service;

import java.io.IOException;
import java.security.SecureRandom;
import java.util.LinkedHashMap;
import java.util.Map;

/** Generates six-digit codes and delivers them through SMTP in production or a local demo inbox in development. */
public final class EmailCodeService {
    private static final SecureRandom RANDOM = new SecureRandom();

    public record MailDispatchResult(String code, String deliveryMode, Map<String, Object> mailPreview) {}

    private EmailCodeService() {}

    public static String generateSixDigitCode() {
        return Integer.toString(100_000 + RANDOM.nextInt(900_000));
    }

    public static MailDispatchResult dispatchVerificationCode(String recipientEmail, String recipientName) {
        String code = generateSixDigitCode();
        Map<String, String> env = System.getenv();
        String host = env.getOrDefault("SMTP_HOST", "").trim();
        boolean production = "production".equalsIgnoreCase(env.getOrDefault("ARTSFERA_ENV", "development"));

        if (!host.isEmpty()) {
            int port = parsePort(env.getOrDefault("SMTP_PORT", "587"));
            boolean implicitTls = Boolean.parseBoolean(env.getOrDefault("SMTP_SSL", "false")) || port == 465;
            boolean startTls = Boolean.parseBoolean(env.getOrDefault("SMTP_STARTTLS", "true"));
            String username = env.getOrDefault("SMTP_USERNAME", "");
            String password = env.getOrDefault("SMTP_PASSWORD", "");
            String from = env.getOrDefault("SMTP_FROM", username.isBlank() ? "noreply@artsfera.ru" : username);
            if (production && !implicitTls && !startTls) {
                throw new IllegalStateException("В production SMTP должен использовать TLS (STARTTLS или SMTP_SSL)");
            }
            if (production && (username.isBlank() || password.isBlank())) {
                throw new IllegalStateException("В production SMTP_USERNAME и SMTP_PASSWORD обязательны");
            }
            try {
                SmtpMailSender.sendVerification(host, port, implicitTls, startTls,
                        username, password, from, recipientEmail, recipientName, code);
            } catch (IOException e) {
                throw new IllegalStateException("Не удалось отправить код подтверждения по SMTP. Проверьте настройки почтового сервера.", e);
            }
            Map<String, Object> sent = new LinkedHashMap<>();
            sent.put("from", from);
            sent.put("to", recipientEmail);
            sent.put("subject", "Код подтверждения ArtСфера");
            sent.put("deliveryMode", "SMTP");
            // Не раскрываем код в API-ответе, браузере или логе production-сервера.
            return new MailDispatchResult(code, "SMTP", sent);
        }

        if (production) {
            throw new IllegalStateException("Для реальной регистрации настройте SMTP_HOST, SMTP_PORT, SMTP_FROM и SMTP-реквизиты в окружении сервера.");
        }

        System.out.printf("[ArtSfera Demo Inbox] verification code generated for %s%n", recipientEmail);
        Map<String, Object> preview = new LinkedHashMap<>();
        preview.put("from", "noreply@artsfera.ru");
        preview.put("to", recipientEmail);
        preview.put("subject", "Код подтверждения почты ArtСфера");
        preview.put("code", code);
        preview.put("sentAt", System.currentTimeMillis());
        preview.put("body", "Здравствуйте, " + recipientName + "! Ваш одноразовый 6-значный код для подтверждения регистрации в ArtСфера: " + code + ". Код действителен 15 минут.");
        return new MailDispatchResult(code, "DEMO_INBOX", preview);
    }

    private static int parsePort(String value) {
        try {
            int port = Integer.parseInt(value.trim());
            if (port < 1 || port > 65535) throw new NumberFormatException();
            return port;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("SMTP_PORT должен быть числом от 1 до 65535");
        }
    }
}
