package com.artsfera.api;

import com.artsfera.http.HttpUtils;
import com.artsfera.model.User;
import com.artsfera.storage.DataStore;
import com.artsfera.storage.JsonCodec;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Центральный REST API маршрутизатор платформы ArtSfera (/api/*).
 * Работает поверх реляционной базы данных SQLite (data/artsfera.sqlite).
 */
public class ApiRouter implements HttpHandler {

    private final DataStore store;

    public ApiRouter(DataStore store) {
        this.store = store;
    }

    @Override
    public void handle(HttpExchange exchange) throws IOException {
        if ("OPTIONS".equalsIgnoreCase(exchange.getRequestMethod())) {
            HttpUtils.addCorsHeaders(exchange);
            exchange.sendResponseHeaders(204, -1);
            return;
        }

        String method = exchange.getRequestMethod().toUpperCase(Locale.ROOT);
        String path = exchange.getRequestURI().getPath();
        Map<String, String> query = HttpUtils.parseQuery(exchange.getRequestURI().getRawQuery());

        String bearerToken = HttpUtils.extractBearerToken(exchange);
        String cookieToken = HttpUtils.extractCookieToken(exchange);
        // Серверная Cookie — первичный источник истины: localStorage может содержать токен
        // от старого входа/другого аккаунта. Bearer используется как fallback для API-клиентов.
        String sessionToken = cookieToken != null ? cookieToken : bearerToken;
        User currentUser = cookieToken != null ? store.getUserBySessionToken(cookieToken) : null;
        if (currentUser == null && bearerToken != null && !bearerToken.equals(cookieToken)) {
            currentUser = store.getUserBySessionToken(bearerToken);
            if (currentUser != null) sessionToken = bearerToken;
        }
        String currentUserId = currentUser != null ? currentUser.getId() : null;

        try {
            // Health & SQLite Database Status
            if (path.equals("/api/health") && "GET".equals(method)) {
                Map<String, Object> ok = new LinkedHashMap<>();
                ok.put("status", "ok");
                ok.put("runtime", "Java " + Runtime.version());
                ok.put("stats", store.getPlatformStats());
                ok.put("database", store.getDatabaseStatus());
                HttpUtils.sendJson(exchange, 200, ok);
                return;
            }

            if (path.equals("/api/db/status") && "GET".equals(method)) {
                HttpUtils.sendJson(exchange, 200, store.getDatabaseStatus());
                return;
            }

            // ==================== AUTH, EMAIL VERIFICATION & SESSIONS ====================

            if ((path.equals("/api/auth/register") || path.equals("/api/auth/register/start")) && "POST".equals(method)) {
                Map<String, Object> body = HttpUtils.readJsonBody(exchange);
                Map<String, Object> step1 = store.startRegistration(body);
                HttpUtils.sendJson(exchange, 200, step1);
                return;
            }

            if (path.equals("/api/auth/register/verify") && "POST".equals(method)) {
                Map<String, Object> body = HttpUtils.readJsonBody(exchange);
                User verifiedUser = store.verifyRegistrationCode(
                        JsonCodec.getString(body, "verificationId", ""),
                        JsonCodec.getString(body, "email", ""),
                        JsonCodec.getString(body, "code", "")
                );
                sendAuthSessionPayload(exchange, 201, verifiedUser);
                return;
            }

            if (path.equals("/api/auth/register/resend") && "POST".equals(method)) {
                Map<String, Object> body = HttpUtils.readJsonBody(exchange);
                Map<String, Object> resent = store.resendVerificationCode(
                        JsonCodec.getString(body, "verificationId", ""),
                        JsonCodec.getString(body, "email", "")
                );
                HttpUtils.sendJson(exchange, 200, resent);
                return;
            }

            if (path.equals("/api/auth/login") && "POST".equals(method)) {
                Map<String, Object> body = HttpUtils.readJsonBody(exchange);
                String identifier = JsonCodec.getString(body, "identifier",
                        JsonCodec.getString(body, "email", ""));
                String password = JsonCodec.getString(body, "password", "");
                try {
                    User user = store.authenticate(identifier, password);
                    sendAuthSessionPayload(exchange, 200, user);
                } catch (DataStore.PendingVerificationException pve) {
                    Map<String, Object> pendingRes = new LinkedHashMap<>();
                    pendingRes.put("verificationRequired", true);
                    pendingRes.put("verificationId", pve.getVerificationId());
                    pendingRes.put("email", pve.getEmail());
                    pendingRes.put("mailPreview", pve.getMailPreview());
                    pendingRes.put("message", pve.getMessage());
                    HttpUtils.sendJson(exchange, 200, pendingRes);
                }
                return;
            }

            if (path.equals("/api/auth/demo") && "POST".equals(method)) {
                Map<String, Object> body = HttpUtils.readJsonBody(exchange);
                String roleType = JsonCodec.getString(body, "role", "client");
                User user = store.getDemoUser(roleType);
                sendAuthSessionPayload(exchange, 200, user);
                return;
            }

            if (path.equals("/api/auth/logout") && "POST".equals(method)) {
                if (sessionToken != null) {
                    store.revokeSession(sessionToken);
                }
                HttpUtils.clearSessionCookie(exchange);
                Map<String, Object> ok = new LinkedHashMap<>();
                ok.put("loggedOut", true);
                HttpUtils.sendJson(exchange, 200, ok);
                return;
            }

            if (path.equals("/api/auth/me") && "GET".equals(method)) {
                User me = requireUser(currentUser);
                // Поддерживаем актуальную Cookie при каждом визите
                if (sessionToken != null) {
                    HttpUtils.setSessionCookie(exchange, sessionToken);
                }
                Map<String, Object> res = new LinkedHashMap<>();
                res.put("user", me.toSelfMap());
                res.put("token", sessionToken);
                res.put("unreadMessages", store.getUnreadCount(me.getId()));
                HttpUtils.sendJson(exchange, 200, res);
                return;
            }

            if (path.equals("/api/auth/profile") && "PUT".equals(method)) {
                User me = requireUser(currentUser);
                Map<String, Object> body = HttpUtils.readJsonBody(exchange);
                User updated = store.updateProfile(me.getId(), body);
                Map<String, Object> res = new LinkedHashMap<>();
                res.put("user", updated.toSelfMap());
                HttpUtils.sendJson(exchange, 200, res);
                return;
            }

            // ==================== WALLET ====================

            if (path.equals("/api/wallet/transactions") && "GET".equals(method)) {
                User me = requireUser(currentUser);
                Map<String, Object> res = new LinkedHashMap<>();
                res.put("transactions", store.getWalletTransactions(me.getId()));
                HttpUtils.sendJson(exchange, 200, res);
                return;
            }

            if (path.equals("/api/wallet/topup") && "POST".equals(method)) {
                User me = requireUser(currentUser);
                Map<String, Object> body = HttpUtils.readJsonBody(exchange);
                long amount = JsonCodec.getLong(body, "amount", 5000L);
                if (amount < 100 || amount > 500_000) {
                    throw new IllegalArgumentException("Сумма пополнения должна быть от 100 до 500 000 ₽");
                }
                User updated = store.adjustWallet(me.getId(), amount);
                Map<String, Object> res = new LinkedHashMap<>();
                res.put("user", updated.toSelfMap());
                res.put("message", "Кошелёк успешно пополнен на " + amount + " ₽");
                HttpUtils.sendJson(exchange, 200, res);
                return;
            }

            if (path.equals("/api/wallet/payout") && "POST".equals(method)) {
                User me = requireUser(currentUser);
                Map<String, Object> body = HttpUtils.readJsonBody(exchange);
                long amount = JsonCodec.getLong(body, "amount", 0L);
                if (amount < 500) {
                    throw new IllegalArgumentException("Минимальная сумма вывода на карту — 500 ₽");
                }
                User updated = store.adjustWallet(me.getId(), -amount);
                Map<String, Object> res = new LinkedHashMap<>();
                res.put("user", updated.toSelfMap());
                res.put("message", "Выплата " + amount + " ₽ отправлена на вашу карту (демо-перевод выполнен)");
                HttpUtils.sendJson(exchange, 200, res);
                return;
            }

            // ==================== IMAGE UPLOADS ====================

            if (path.equals("/api/uploads") && "POST".equals(method)) {
                requireUser(currentUser);
                Map<String, Object> body = HttpUtils.readJsonBody(exchange);
                String dataUrl = JsonCodec.getString(body, "dataUrl", "");
                if (!dataUrl.startsWith("data:image/")) {
                    throw new IllegalArgumentException("Поддерживаются только изображения (PNG, JPEG, WebP, GIF)");
                }
                int commaIdx = dataUrl.indexOf(',');
                if (commaIdx < 0) {
                    throw new IllegalArgumentException("Некорректный формат изображения Base64");
                }
                String header = dataUrl.substring(5, commaIdx).toLowerCase(Locale.ROOT);
                String ext = "png";
                if (header.startsWith("image/jpeg") || header.startsWith("image/jpg")) ext = "jpg";
                else if (header.startsWith("image/webp")) ext = "webp";
                else if (header.startsWith("image/gif")) ext = "gif";

                byte[] bytes = Base64.getDecoder().decode(dataUrl.substring(commaIdx + 1));
                if (bytes.length > 12 * 1024 * 1024) {
                    throw new IllegalArgumentException("Размер файла не должен превышать 12 МБ");
                }

                String filename = "art_" + System.currentTimeMillis() + "_"
                        + UUID.randomUUID().toString().substring(0, 6) + "." + ext;
                Path target = store.getUploadsDir().resolve(filename);
                Files.write(target, bytes);

                Map<String, Object> res = new LinkedHashMap<>();
                res.put("url", "/uploads/" + filename);
                res.put("size", bytes.length);
                HttpUtils.sendJson(exchange, 201, res);
                return;
            }

            // ==================== ARTWORKS ====================

            if (path.equals("/api/artworks/suggest") && "GET".equals(method)) {
                List<String> suggestions = store.suggestSearchTerms(query.getOrDefault("q", ""));
                Map<String, Object> res = new LinkedHashMap<>();
                res.put("suggestions", suggestions);
                HttpUtils.sendJson(exchange, 200, res);
                return;
            }

            if (path.equals("/api/artworks") && "GET".equals(method)) {
                List<Map<String, Object>> list = store.queryArtworks(
                        query.getOrDefault("q", ""),
                        query.getOrDefault("category", "all"),
                        query.getOrDefault("artistId", ""),
                        "true".equalsIgnoreCase(query.get("forSale")),
                        "true".equalsIgnoreCase(query.get("liked")),
                        query.getOrDefault("sort", "recommended"),
                        currentUserId
                );
                Map<String, Object> res = new LinkedHashMap<>();
                res.put("artworks", list);
                res.put("stats", store.getPlatformStats());
                HttpUtils.sendJson(exchange, 200, res);
                return;
            }

            if (path.equals("/api/artworks") && "POST".equals(method)) {
                User me = requireUser(currentUser);
                Map<String, Object> body = HttpUtils.readJsonBody(exchange);
                Map<String, Object> created = store.createArtwork(me.getId(), body);
                HttpUtils.sendJson(exchange, 201, created);
                return;
            }

            if (path.startsWith("/api/artworks/")) {
                String rest = path.substring("/api/artworks/".length());
                String[] parts = rest.split("/");
                String artworkId = parts[0];

                if (parts.length == 1 && "GET".equals(method)) {
                    HttpUtils.sendJson(exchange, 200, store.getArtworkDetail(artworkId, currentUserId));
                    return;
                }
                if (parts.length == 1 && "DELETE".equals(method)) {
                    User me = requireUser(currentUser);
                    store.deleteArtwork(artworkId, me.getId());
                    Map<String, Object> ok = new LinkedHashMap<>();
                    ok.put("deleted", true);
                    HttpUtils.sendJson(exchange, 200, ok);
                    return;
                }
                if (parts.length == 2 && "like".equals(parts[1]) && "POST".equals(method)) {
                    User me = requireUser(currentUser);
                    HttpUtils.sendJson(exchange, 200, store.toggleLike(artworkId, me.getId()));
                    return;
                }
                if (parts.length == 2 && "comments".equals(parts[1]) && "POST".equals(method)) {
                    User me = requireUser(currentUser);
                    Map<String, Object> body = HttpUtils.readJsonBody(exchange);
                    Map<String, Object> comment = store.addComment(
                            artworkId, me.getId(), JsonCodec.getString(body, "text", ""));
                    HttpUtils.sendJson(exchange, 201, comment);
                    return;
                }
            }

            // ==================== ARTISTS ====================

            if (path.equals("/api/artists") && "GET".equals(method)) {
                List<Map<String, Object>> artists = store.listArtists(
                        query.getOrDefault("q", ""),
                        "true".equalsIgnoreCase(query.get("open"))
                );
                Map<String, Object> res = new LinkedHashMap<>();
                res.put("artists", artists);
                HttpUtils.sendJson(exchange, 200, res);
                return;
            }

            if (path.startsWith("/api/artists/") && "GET".equals(method)) {
                String artistId = path.substring("/api/artists/".length());
                HttpUtils.sendJson(exchange, 200, store.getArtistProfile(artistId, currentUserId));
                return;
            }

            // ==================== MESSAGES & CONVERSATIONS ====================

            if (path.equals("/api/messages/conversations") && "GET".equals(method)) {
                User me = requireUser(currentUser);
                Map<String, Object> res = new LinkedHashMap<>();
                res.put("conversations", store.getConversationsForUser(me.getId()));
                res.put("unreadTotal", store.getUnreadCount(me.getId()));
                HttpUtils.sendJson(exchange, 200, res);
                return;
            }

            if (path.equals("/api/messages") && "POST".equals(method)) {
                User me = requireUser(currentUser);
                Map<String, Object> body = HttpUtils.readJsonBody(exchange);
                HttpUtils.sendJson(exchange, 201, store.sendMessage(me.getId(), body));
                return;
            }

            if (path.startsWith("/api/messages/") && "GET".equals(method)) {
                User me = requireUser(currentUser);
                String partnerId = path.substring("/api/messages/".length());
                HttpUtils.sendJson(exchange, 200, store.getConversationThread(me.getId(), partnerId));
                return;
            }

            // ==================== ORDERS & SAFE DEAL CHECKOUT ====================

            if (path.equals("/api/orders") && "GET".equals(method)) {
                User me = requireUser(currentUser);
                Map<String, Object> res = new LinkedHashMap<>();
                res.put("orders", store.listOrdersForUser(me.getId()));
                HttpUtils.sendJson(exchange, 200, res);
                return;
            }

            if (path.equals("/api/orders") && "POST".equals(method)) {
                User me = requireUser(currentUser);
                Map<String, Object> body = HttpUtils.readJsonBody(exchange);
                HttpUtils.sendJson(exchange, 201, store.createOrder(me.getId(), body));
                return;
            }

            if (path.startsWith("/api/orders/")) {
                User me = requireUser(currentUser);
                String rest = path.substring("/api/orders/".length());
                String[] parts = rest.split("/");
                String orderId = parts[0];

                if (parts.length == 1 && "GET".equals(method)) {
                    HttpUtils.sendJson(exchange, 200, store.getOrderDetail(orderId, me.getId()));
                    return;
                }
                if (parts.length == 2 && "pay".equals(parts[1]) && "POST".equals(method)) {
                    Map<String, Object> body = HttpUtils.readJsonBody(exchange);
                    HttpUtils.sendJson(exchange, 200, store.payOrder(orderId, me.getId(), body));
                    return;
                }
                if (parts.length == 2 && "status".equals(parts[1]) && "POST".equals(method)) {
                    Map<String, Object> body = HttpUtils.readJsonBody(exchange);
                    HttpUtils.sendJson(exchange, 200, store.updateOrderStatus(orderId, me.getId(), body));
                    return;
                }
            }

            if (path.startsWith("/api/receipts/") && "GET".equals(method)) {
                User me = requireUser(currentUser);
                String orderId = path.substring("/api/receipts/".length());
                HttpUtils.sendJson(exchange, 200, store.getReceiptByOrderId(orderId, me.getId()));
                return;
            }

            HttpUtils.sendError(exchange, 404, "Маршрут API не найден: " + method + " " + path);
        } catch (SecurityException se) {
            HttpUtils.sendError(exchange, 401, se.getMessage());
        } catch (IllegalArgumentException iae) {
            HttpUtils.sendError(exchange, 400, iae.getMessage());
        } catch (Exception e) {
            e.printStackTrace();
            HttpUtils.sendError(exchange, 500, "Внутренняя ошибка сервера: " + e.getMessage());
        }
    }

    private User requireUser(User currentUser) {
        if (currentUser == null) {
            throw new SecurityException("Пожалуйста, войдите в аккаунт или зарегистрируйтесь");
        }
        return currentUser;
    }

    private void sendAuthSessionPayload(HttpExchange exchange, int code, User user) throws IOException {
        String token = store.createSession(user);
        HttpUtils.setSessionCookie(exchange, token);
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("token", token);
        res.put("user", user.toSelfMap());
        res.put("unreadMessages", store.getUnreadCount(user.getId()));
        HttpUtils.sendJson(exchange, code, res);
    }
}
