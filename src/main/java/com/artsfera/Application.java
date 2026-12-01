package com.artsfera;

import com.artsfera.api.ApiRouter;
import com.artsfera.http.HttpUtils;
import com.artsfera.storage.DataStore;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Executors;

/**
 * Точка входа веб-приложения ArtSfera на Java 21.
 * Запускает многопоточный HTTP-сервер на виртуальных потоках (Project Loom Virtual Threads)
 * по адресу 0.0.0.0:8080, обслуживая REST API, загруженные рисунки и веб-интерфейс.
 */
public class Application {

    public static void main(String[] args) throws IOException {
        int port = Integer.parseInt(System.getenv().getOrDefault("PORT", "8080"));
        Path rootDir = Path.of("").toAbsolutePath().normalize();
        Path dataDir = Path.of(System.getenv().getOrDefault("ARTSFERA_DATA_DIR", rootDir.resolve("data").toString()))
                .toAbsolutePath().normalize();
        Path staticDir = Path.of(System.getenv().getOrDefault("ARTSFERA_STATIC_DIR",
                rootDir.resolve("src/main/resources/static").toString())).toAbsolutePath().normalize();

        DataStore store = new DataStore(dataDir);
        ApiRouter apiRouter = new ApiRouter(store);

        HttpServer server = HttpServer.create(new InetSocketAddress("0.0.0.0", port), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());

        // REST API
        server.createContext("/api", apiRouter);

        // Загруженные пользователями рисунки (/uploads/*)
        server.createContext("/uploads/", exchange -> {
            String rel = exchange.getRequestURI().getPath().substring("/uploads/".length());
            if (rel.contains("..") || rel.contains("/") || rel.contains("\\")) {
                HttpUtils.sendError(exchange, 400, "Недопустимое имя файла");
                return;
            }
            Path file = store.getUploadsDir().resolve(rel).normalize();
            if (!file.startsWith(store.getUploadsDir())) {
                HttpUtils.sendError(exchange, 403, "Доступ запрещён");
                return;
            }
            HttpUtils.serveFile(exchange, file);
        });

        // Статические ресурсы и SPA-маршрутизация (галерея, художники, чат, заказы, оплата, регистрация)
        server.createContext("/", exchange -> {
            if ("OPTIONS".equalsIgnoreCase(exchange.getRequestMethod())) {
                HttpUtils.addCorsHeaders(exchange);
                exchange.sendResponseHeaders(204, -1);
                return;
            }
            String reqPath = exchange.getRequestURI().getPath();
            if (reqPath == null || reqPath.equals("/")) {
                reqPath = "/index.html";
            }
            Path resolved = staticDir.resolve(reqPath.substring(1)).normalize();
            if (resolved.startsWith(staticDir) && Files.exists(resolved) && !Files.isDirectory(resolved)) {
                HttpUtils.serveFile(exchange, resolved);
                return;
            }
            // Поддержка чистых клиентских URL (/gallery, /artists, /messages, /orders, /checkout, /auth, /publish)
            Path indexHtml = staticDir.resolve("index.html");
            if (Files.exists(indexHtml)) {
                HttpUtils.serveFile(exchange, indexHtml);
            } else {
                HttpUtils.sendError(exchange, 404, "Страница не найдена");
            }
        });

        server.start();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            server.stop(1);
            store.getDatabase().close();
        }));
        System.out.printf("ArtSfera Studio (Java %s + SQLite) запущена на http://0.0.0.0:%d%n", Runtime.version(), port);
    }
}
