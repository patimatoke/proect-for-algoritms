package com.artsfera.http;

import com.artsfera.storage.JsonCodec;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * HTTP-утилиты для разбора запросов, управления постоянными сессионными Cookie,
 * формирования JSON-ответов и раздачи статики (Java 21 HttpServer).
 */
public final class HttpUtils {

    public static final String SESSION_COOKIE_NAME = "artsfera_sid";
    private static final int MAX_BODY_BYTES = 16 * 1024 * 1024; // 16 MB для загрузки рисунков
    private static final long COOKIE_MAX_AGE_SECONDS = 30L * 24 * 60 * 60; // 30 дней

    private HttpUtils() {
    }

    public static void addCorsHeaders(HttpExchange exchange) {
        Headers h = exchange.getResponseHeaders();
        String origin = exchange.getRequestHeaders().getFirst("Origin");
        h.set("Access-Control-Allow-Origin", (origin != null && !origin.isBlank()) ? origin : "*");
        h.set("Access-Control-Allow-Methods", "GET, POST, PUT, DELETE, OPTIONS");
        h.set("Access-Control-Allow-Headers", "Content-Type, Authorization, Accept");
        h.set("Access-Control-Allow-Credentials", "true");
    }

    public static void setSessionCookie(HttpExchange exchange, String token) {
        // Платформа работает за HTTPS reverse proxy и может быть встроена в cross-site preview iframe.
        // SameSite=None без Secure блокируется современными браузерами, а Lax не передаётся в iframe.
        String attrs = "Path=/; Max-Age=" + COOKIE_MAX_AGE_SECONDS + "; SameSite=None; Secure; HttpOnly";
        exchange.getResponseHeaders().add("Set-Cookie", SESSION_COOKIE_NAME + "=" + token + "; " + attrs);
    }

    public static void clearSessionCookie(HttpExchange exchange) {
        String attrs = "Path=/; Max-Age=0; SameSite=None; Secure; HttpOnly";
        exchange.getResponseHeaders().add("Set-Cookie", SESSION_COOKIE_NAME + "=; " + attrs);
    }

    /** Извлекает Bearer-токен отдельно, чтобы сервер мог проверить резервную Cookie при устаревшем токене. */
    public static String extractBearerToken(HttpExchange exchange) {
        String authHeader = exchange.getRequestHeaders().getFirst("Authorization");
        if (authHeader == null || authHeader.length() < 7 || !authHeader.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return null;
        }
        String token = authHeader.substring(7).trim();
        return token.isEmpty() ? null : token;
    }

    /** Извлекает постоянную HTTP Cookie сессии. */
    public static String extractCookieToken(HttpExchange exchange) {
        String cookieHeader = exchange.getRequestHeaders().getFirst("Cookie");
        if (cookieHeader == null || cookieHeader.isBlank()) return null;
        for (String part : cookieHeader.split(";")) {
            String trimmed = part.trim();
            int eq = trimmed.indexOf('=');
            if (eq > 0) {
                String name = trimmed.substring(0, eq).trim();
                String val = trimmed.substring(eq + 1).trim();
                if (SESSION_COOKIE_NAME.equals(name) && !val.isEmpty()) return val;
            }
        }
        return null;
    }

    /**
     * Возвращает предпочтительный токен. В обработчике авторизации токены проверяются по очереди,
     * чтобы повреждённый/устаревший Bearer не перекрывал корректную Cookie.
     */
    public static String extractSessionToken(HttpExchange exchange) {
        String bearer = extractBearerToken(exchange);
        return bearer != null ? bearer : extractCookieToken(exchange);
    }

    public static void sendJson(HttpExchange exchange, int statusCode, Object payload) throws IOException {
        addCorsHeaders(exchange);
        byte[] bytes = JsonCodec.stringify(payload).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(statusCode, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    public static void sendError(HttpExchange exchange, int statusCode, String message) throws IOException {
        Map<String, Object> err = new LinkedHashMap<>();
        err.put("error", message);
        sendJson(exchange, statusCode, err);
    }

    public static Map<String, Object> readJsonBody(HttpExchange exchange) throws IOException {
        try (InputStream is = exchange.getRequestBody()) {
            byte[] data = is.readNBytes(MAX_BODY_BYTES);
            if (data.length == 0) {
                return new LinkedHashMap<>();
            }
            String str = new String(data, StandardCharsets.UTF_8);
            return JsonCodec.parseObject(str);
        }
    }

    public static Map<String, String> parseQuery(String rawQuery) {
        Map<String, String> params = new LinkedHashMap<>();
        if (rawQuery == null || rawQuery.isBlank()) return params;
        for (String pair : rawQuery.split("&")) {
            if (pair.isEmpty()) continue;
            int eq = pair.indexOf('=');
            if (eq >= 0) {
                String k = URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8);
                String v = URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8);
                params.put(k, v);
            } else {
                String k = URLDecoder.decode(pair, StandardCharsets.UTF_8);
                params.put(k, "");
            }
        }
        return params;
    }

    public static void serveFile(HttpExchange exchange, Path file) throws IOException {
        addCorsHeaders(exchange);
        if (!Files.exists(file) || Files.isDirectory(file)) {
            sendError(exchange, 404, "Файл не найден");
            return;
        }
        String contentType = guessContentType(file.getFileName().toString());
        byte[] content = Files.readAllBytes(file);
        exchange.getResponseHeaders().set("Content-Type", contentType);
        if (contentType.startsWith("image/")) {
            exchange.getResponseHeaders().set("Cache-Control", "public, max-age=3600");
        } else {
            exchange.getResponseHeaders().set("Cache-Control", "no-cache");
        }
        exchange.sendResponseHeaders(200, content.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(content);
        }
    }

    public static String guessContentType(String fileName) {
        String lower = fileName.toLowerCase();
        if (lower.endsWith(".html")) return "text/html; charset=utf-8";
        if (lower.endsWith(".css")) return "text/css; charset=utf-8";
        if (lower.endsWith(".js") || lower.endsWith(".mjs")) return "application/javascript; charset=utf-8";
        if (lower.endsWith(".json")) return "application/json; charset=utf-8";
        if (lower.endsWith(".webmanifest")) return "application/manifest+json; charset=utf-8";
        if (lower.endsWith(".svg")) return "image/svg+xml";
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
        if (lower.endsWith(".webp")) return "image/webp";
        if (lower.endsWith(".gif")) return "image/gif";
        if (lower.endsWith(".ico")) return "image/x-icon";
        return "application/octet-stream";
    }
}
