package com.artsfera.storage;

import com.artsfera.algorithms.ArtworkSorter;
import com.artsfera.algorithms.PaymentValidator;
import com.artsfera.algorithms.RecommendationEngine;
import com.artsfera.algorithms.SearchEngine;
import com.artsfera.algorithms.SecurityCrypto;
import com.artsfera.database.SqliteDatabase;
import com.artsfera.model.Artwork;
import com.artsfera.model.Comment;
import com.artsfera.model.Message;
import com.artsfera.model.Order;
import com.artsfera.model.PaymentReceipt;
import com.artsfera.model.User;
import com.artsfera.service.EmailCodeService;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Полноценное реляционное хранилище платформы ArtSfera на базе SQLite 3 (data/artsfera.sqlite).
 * Все сущности (аккаунты, сессии, коды подтверждения почты, рисунки, лайки, комментарии,
 * личные сообщения, заказы, чеки и транзакции кошелька) хранятся в SQL-таблицах с ACID-транзакциями.
 */
public class DataStore {

    private static final Locale RU = Locale.forLanguageTag("ru");
    private static final long SESSION_TTL_MS = 30L * 24 * 60 * 60 * 1000; // 30 дней
    private static final long VERIFY_CODE_TTL_MS = 15L * 60 * 1000; // 15 минут

    private static final String[] AVATAR_COLORS = {
            "#5B4BFF", "#0EA5E9", "#10B981", "#8B5CF6", "#F43F5E", "#F59E0B", "#334155"
    };

    /**
     * Специальное исключение, когда пользователь пытается войти в аккаунт, ожидающий ввода кода из письма.
     */
    public static class PendingVerificationException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final String verificationId;
        private final String email;
        private final Map<String, Object> mailPreview;

        public PendingVerificationException(String message, String verificationId, String email, Map<String, Object> mailPreview) {
            super(message);
            this.verificationId = verificationId;
            this.email = email;
            this.mailPreview = mailPreview;
        }

        public String getVerificationId() { return verificationId; }
        public String getEmail() { return email; }
        public Map<String, Object> getMailPreview() { return mailPreview; }
    }

    private final Path dataDir;
    private final Path uploadsDir;
    private final SqliteDatabase db;
    private final SearchEngine searchEngine = new SearchEngine();

    public DataStore(Path dataDir) {
        this.dataDir = dataDir.toAbsolutePath().normalize();
        try {
            Files.createDirectories(this.dataDir);
            this.uploadsDir = this.dataDir.resolve("uploads");
            Files.createDirectories(this.uploadsDir);
        } catch (IOException e) {
            throw new IllegalStateException("Не удалось подготовить директорию данных: " + dataDir, e);
        }

        this.db = new SqliteDatabase(this.dataDir.resolve("artsfera.sqlite"));
        initializeSchemaAndSeed();
    }

    public Path getUploadsDir() {
        return uploadsDir;
    }

    public SqliteDatabase getDatabase() {
        return db;
    }

    private synchronized void initializeSchemaAndSeed() {
        String ddl = loadSchemaSql();
        db.executeScript(ddl);

        Map<String, Object> countRow = db.queryOne("SELECT COUNT(*) AS cnt FROM users");
        int userCount = countRow != null ? JsonCodec.getInt(countRow, "cnt", 0) : 0;

        if (userCount == 0) {
            Path legacyJson = dataDir.resolve("db.json");
            if (Files.exists(legacyJson)) {
                migrateFromLegacyJson(legacyJson);
            } else {
                db.inTransactionVoid(this::seedInitialDataSql);
            }
        }
        rebuildSearchIndexFromSql();
    }

    private String loadSchemaSql() {
        Path schemaPath = Path.of("src/main/resources/sql/schema.sql");
        try {
            if (Files.exists(schemaPath)) {
                return Files.readString(schemaPath, StandardCharsets.UTF_8);
            }
            try (var is = DataStore.class.getResourceAsStream("/sql/schema.sql")) {
                if (is != null) {
                    return new String(is.readAllBytes(), StandardCharsets.UTF_8);
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException("Не удалось прочитать schema.sql", e);
        }
        throw new IllegalStateException("Файл SQL-схемы src/main/resources/sql/schema.sql не найден");
    }

    private synchronized void rebuildSearchIndexFromSql() {
        List<Artwork> allArtworks = loadAllArtworksFromSql();
        Map<String, User> usersMap = loadAllUsersMapFromSql();
        searchEngine.rebuildIndex(allArtworks, usersMap);
    }

    private Map<String, User> loadAllUsersMapFromSql() {
        List<Map<String, Object>> rows = db.query("SELECT * FROM users");
        Map<String, User> out = new LinkedHashMap<>();
        for (Map<String, Object> r : rows) {
            User u = User.fromSqlRow(r);
            out.put(u.getId(), u);
        }
        return out;
    }

    private List<Artwork> loadAllArtworksFromSql() {
        List<Map<String, Object>> rows = db.query("SELECT * FROM artworks");
        Map<String, List<String>> likesByArt = new LinkedHashMap<>();
        for (Map<String, Object> lr : db.query("SELECT artwork_id, user_id FROM artwork_likes")) {
            String aid = JsonCodec.getString(lr, "artwork_id", "");
            String uid = JsonCodec.getString(lr, "user_id", "");
            likesByArt.computeIfAbsent(aid, k -> new ArrayList<>()).add(uid);
        }

        List<Artwork> list = new ArrayList<>(rows.size());
        for (Map<String, Object> r : rows) {
            list.add(artworkFromSqlRow(r, likesByArt.getOrDefault(JsonCodec.getString(r, "id", ""), List.of())));
        }
        return list;
    }

    private Artwork artworkFromSqlRow(Map<String, Object> r, List<String> likedUsers) {
        Artwork a = new Artwork();
        a.setId(JsonCodec.getString(r, "id", ""));
        a.setArtistId(JsonCodec.getString(r, "artist_id", ""));
        a.setTitle(JsonCodec.getString(r, "title", ""));
        a.setDescription(JsonCodec.getString(r, "description", ""));
        a.setCategory(JsonCodec.getString(r, "category", "Цифровая живопись"));
        a.setTechnique(JsonCodec.getString(r, "technique", ""));
        a.setDimensions(JsonCodec.getString(r, "dimensions", ""));
        a.setImageUrl(JsonCodec.getString(r, "image_url", ""));
        String tagsJson = JsonCodec.getString(r, "tags_json", "[]");
        List<String> tags = new ArrayList<>();
        for (Object item : JsonCodec.asList(JsonCodec.parse(tagsJson))) {
            if (item != null && !String.valueOf(item).isBlank()) {
                tags.add(String.valueOf(item).trim());
            }
        }
        a.setTags(tags);
        a.setForSale(JsonCodec.getInt(r, "for_sale", 0) != 0);
        a.setPrice(JsonCodec.getLong(r, "price", 0L));
        a.setSold(JsonCodec.getInt(r, "sold", 0) != 0);
        a.setViews(JsonCodec.getInt(r, "views", 0));
        a.setCreatedAt(JsonCodec.getLong(r, "created_at", System.currentTimeMillis()));
        a.setLikedByUserIds(new ArrayList<>(likedUsers));
        return a;
    }

    private Order orderFromSqlRow(Map<String, Object> r) {
        if (r == null) return null;
        Order o = new Order();
        o.setId(JsonCodec.getString(r, "id", ""));
        o.setOrderNumber(JsonCodec.getString(r, "order_number", ""));
        o.setType(JsonCodec.getString(r, "type", "CUSTOM_COMMISSION"));
        o.setArtworkId(JsonCodec.getString(r, "artwork_id", ""));
        o.setClientId(JsonCodec.getString(r, "client_id", ""));
        o.setArtistId(JsonCodec.getString(r, "artist_id", ""));
        o.setTitle(JsonCodec.getString(r, "title", ""));
        o.setDescription(JsonCodec.getString(r, "description", ""));
        o.setDeadlineDays(JsonCodec.getInt(r, "deadline_days", 7));
        o.setReferenceImageUrl(JsonCodec.getString(r, "reference_image_url", ""));
        o.setDeliveredImageUrl(JsonCodec.getString(r, "delivered_image_url", ""));
        o.setDeliveryNote(JsonCodec.getString(r, "delivery_note", ""));
        o.setPrice(JsonCodec.getLong(r, "price", 0L));
        o.setEscrowFee(JsonCodec.getLong(r, "escrow_fee", 0L));
        o.setTotalAmount(JsonCodec.getLong(r, "total_amount", 0L));
        o.setStatus(JsonCodec.getString(r, "status", "AWAITING_PAYMENT"));
        o.setPaymentMethod(JsonCodec.getString(r, "payment_method", ""));
        o.setReceiptNumber(JsonCodec.getString(r, "receipt_number", ""));
        o.setPaidAt(JsonCodec.getLong(r, "paid_at", 0L));
        o.setCompletedAt(JsonCodec.getLong(r, "completed_at", 0L));
        o.setReviewRating(JsonCodec.getInt(r, "review_rating", 0));
        o.setReviewComment(JsonCodec.getString(r, "review_comment", ""));
        o.setCreatedAt(JsonCodec.getLong(r, "created_at", System.currentTimeMillis()));
        return o;
    }

    private PaymentReceipt receiptFromSqlRow(Map<String, Object> r) {
        if (r == null) return null;
        PaymentReceipt rec = new PaymentReceipt();
        rec.setId(JsonCodec.getString(r, "id", ""));
        rec.setReceiptNumber(JsonCodec.getString(r, "receipt_number", ""));
        rec.setOrderId(JsonCodec.getString(r, "order_id", ""));
        rec.setOrderNumber(JsonCodec.getString(r, "order_number", ""));
        rec.setOrderTitle(JsonCodec.getString(r, "order_title", ""));
        rec.setPayerId(JsonCodec.getString(r, "payer_id", ""));
        rec.setPayerName(JsonCodec.getString(r, "payer_name", ""));
        rec.setArtistId(JsonCodec.getString(r, "artist_id", ""));
        rec.setArtistName(JsonCodec.getString(r, "artist_name", ""));
        rec.setItemPrice(JsonCodec.getLong(r, "item_price", 0L));
        rec.setEscrowFee(JsonCodec.getLong(r, "escrow_fee", 0L));
        rec.setTotalPaid(JsonCodec.getLong(r, "total_paid", 0L));
        rec.setPaymentMethod(JsonCodec.getString(r, "payment_method", "CARD"));
        rec.setCardBrand(JsonCodec.getString(r, "card_brand", ""));
        rec.setMaskedAccount(JsonCodec.getString(r, "masked_account", ""));
        rec.setEscrowStatus(JsonCodec.getString(r, "escrow_status", "HELD_IN_ESCROW"));
        rec.setCreatedAt(JsonCodec.getLong(r, "created_at", System.currentTimeMillis()));
        return rec;
    }

    private void insertUserSql(User u) {
        db.execute("""
                INSERT INTO users (
                    id, name, username, email, password_hash, password_salt, email_verified,
                    role, avatar_color, avatar_url, bio, specialization, city,
                    min_commission_price, accepting_commissions, wallet_balance, rating, reviews_count, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                u.getId(), u.getName(), u.getUsername(), u.getEmail(),
                u.getPasswordHash(), u.getPasswordSalt(), u.isEmailVerified() ? 1 : 0,
                u.getRole(), u.getAvatarColor(), u.getAvatarUrl() != null ? u.getAvatarUrl() : "",
                u.getBio() != null ? u.getBio() : "",
                u.getSpecialization() != null ? u.getSpecialization() : "",
                u.getCity() != null ? u.getCity() : "",
                u.getMinCommissionPrice(), u.isAcceptingCommissions() ? 1 : 0,
                u.getWalletBalance(), u.getRating(), u.getReviewsCount(), u.getCreatedAt()
        );
    }

    private void insertArtworkSql(Artwork a) {
        db.execute("""
                INSERT INTO artworks (
                    id, artist_id, title, description, category, technique, dimensions,
                    image_url, tags_json, for_sale, price, sold, views, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                a.getId(), a.getArtistId(), a.getTitle(),
                a.getDescription() != null ? a.getDescription() : "",
                a.getCategory() != null ? a.getCategory() : "Цифровая живопись",
                a.getTechnique() != null ? a.getTechnique() : "",
                a.getDimensions() != null ? a.getDimensions() : "",
                a.getImageUrl(), JsonCodec.stringify(a.getTags()),
                a.isForSale() ? 1 : 0, a.getPrice(), a.isSold() ? 1 : 0,
                a.getViews(), a.getCreatedAt()
        );
        for (String uid : a.getLikedByUserIds()) {
            db.execute("INSERT OR IGNORE INTO artwork_likes (artwork_id, user_id, created_at) VALUES (?, ?, ?)",
                    a.getId(), uid, a.getCreatedAt());
        }
    }

    private void insertOrderSql(Order o) {
        db.execute("""
                INSERT INTO orders (
                    id, order_number, type, artwork_id, client_id, artist_id, title, description,
                    deadline_days, reference_image_url, delivered_image_url, delivery_note,
                    price, escrow_fee, total_amount, status, payment_method, receipt_number,
                    paid_at, completed_at, review_rating, review_comment, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                o.getId(), o.getOrderNumber(), o.getType(),
                o.getArtworkId() != null ? o.getArtworkId() : "",
                o.getClientId(), o.getArtistId(), o.getTitle(),
                o.getDescription() != null ? o.getDescription() : "",
                o.getDeadlineDays(),
                o.getReferenceImageUrl() != null ? o.getReferenceImageUrl() : "",
                o.getDeliveredImageUrl() != null ? o.getDeliveredImageUrl() : "",
                o.getDeliveryNote() != null ? o.getDeliveryNote() : "",
                o.getPrice(), o.getEscrowFee(), o.getTotalAmount(), o.getStatus(),
                o.getPaymentMethod() != null ? o.getPaymentMethod() : "",
                o.getReceiptNumber() != null ? o.getReceiptNumber() : "",
                o.getPaidAt(), o.getCompletedAt(), o.getReviewRating(),
                o.getReviewComment() != null ? o.getReviewComment() : "",
                o.getCreatedAt()
        );
    }

    private void insertReceiptSql(PaymentReceipt r) {
        db.execute("""
                INSERT INTO payment_receipts (
                    id, receipt_number, order_id, order_number, order_title,
                    payer_id, payer_name, artist_id, artist_name,
                    item_price, escrow_fee, total_paid, payment_method,
                    card_brand, masked_account, escrow_status, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                r.getId(), r.getReceiptNumber(), r.getOrderId(), r.getOrderNumber(), r.getOrderTitle(),
                r.getPayerId(), r.getPayerName(), r.getArtistId(), r.getArtistName(),
                r.getItemPrice(), r.getEscrowFee(), r.getTotalPaid(), r.getPaymentMethod(),
                r.getCardBrand() != null ? r.getCardBrand() : "",
                r.getMaskedAccount() != null ? r.getMaskedAccount() : "",
                r.getEscrowStatus(), r.getCreatedAt()
        );
    }

    private void insertWalletTxSql(String userId, String txType, long amount, String description) {
        db.execute("""
                INSERT INTO wallet_transactions (id, user_id, tx_type, amount, description, created_at)
                VALUES (?, ?, ?, ?, ?, ?)
                """,
                "wtx-" + UUID.randomUUID().toString().substring(0, 8),
                userId, txType, amount, description, System.currentTimeMillis()
        );
    }

    /**
     * Автоматический перенос ранее созданных данных (включая созданные пользователем аккаунты)
     * из legacy data/db.json в реляционную базу SQLite data/artsfera.sqlite.
     */
    private void migrateFromLegacyJson(Path legacyJson) {
        try {
            String raw = Files.readString(legacyJson, StandardCharsets.UTF_8);
            Map<String, Object> root = JsonCodec.parseObject(raw);
            db.inTransactionVoid(() -> {
                int seq = JsonCodec.getInt(root, "orderSeq", 1050);
                db.execute("INSERT OR REPLACE INTO app_meta (meta_key, meta_value) VALUES ('order_seq', ?)", String.valueOf(seq));

                for (Object o : JsonCodec.asList(root.get("users"))) {
                    User u = User.fromMap(JsonCodec.asMap(o));
                    u.setEmailVerified(true);
                    insertUserSql(u);
                }
                for (Object o : JsonCodec.asList(root.get("artworks"))) {
                    Artwork a = Artwork.fromMap(JsonCodec.asMap(o));
                    insertArtworkSql(a);
                }
                for (Object o : JsonCodec.asList(root.get("comments"))) {
                    Comment c = Comment.fromMap(JsonCodec.asMap(o));
                    db.execute("INSERT OR IGNORE INTO comments (id, artwork_id, author_id, text, created_at) VALUES (?, ?, ?, ?, ?)",
                            c.getId(), c.getArtworkId(), c.getAuthorId(), c.getText(), c.getCreatedAt());
                }
                for (Object o : JsonCodec.asList(root.get("messages"))) {
                    Message m = Message.fromMap(JsonCodec.asMap(o));
                    db.execute("""
                            INSERT OR IGNORE INTO messages (
                                id, conversation_key, sender_id, recipient_id, text,
                                attachment_url, related_artwork_id, related_order_id, is_read, created_at
                            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                            """,
                            m.getId(), m.getConversationKey(), m.getSenderId(), m.getRecipientId(),
                            m.getText(), m.getAttachmentUrl(), m.getRelatedArtworkId(), m.getRelatedOrderId(),
                            m.isRead() ? 1 : 0, m.getCreatedAt());
                }
                for (Object o : JsonCodec.asList(root.get("orders"))) {
                    Order ord = Order.fromMap(JsonCodec.asMap(o));
                    insertOrderSql(ord);
                }
                for (Object o : JsonCodec.asList(root.get("receipts"))) {
                    PaymentReceipt r = PaymentReceipt.fromMap(JsonCodec.asMap(o));
                    insertReceiptSql(r);
                }
            });
            System.out.println("[ArtSfera SQL] Данные успешно перенесены в реляционную БД SQLite: " + db.getDbFile());
        } catch (Exception e) {
            System.err.println("[ArtSfera SQL] Не удалось импортировать db.json, инициализируем начальную БД: " + e.getMessage());
            db.inTransactionVoid(this::seedInitialDataSql);
        }
    }

    private int nextOrderSequence() {
        Map<String, Object> row = db.queryOne("SELECT meta_value FROM app_meta WHERE meta_key = 'order_seq'");
        int current = row != null ? Integer.parseInt(JsonCodec.getString(row, "meta_value", "1050")) : 1050;
        int next = current + 1;
        db.execute("INSERT OR REPLACE INTO app_meta (meta_key, meta_value) VALUES ('order_seq', ?)", String.valueOf(next));
        return next;
    }

    private void seedInitialDataSql() {
        long now = System.currentTimeMillis();
        long hour = 3_600_000L;
        long day = 24 * hour;

        db.execute("INSERT OR REPLACE INTO app_meta (meta_key, meta_value) VALUES ('order_seq', '1045')");

        User alina = makeSeedUser("u-alina", "Алина Морозова", "alina_art", "alina@artsfera.ru", "artist123",
                "ARTIST", "#5B4BFF",
                "Концепт-художник и цифровой иллюстратор с 6-летним опытом. Создаю атмосферные миры, обложки для книг и инди-игр, фэнтези-персонажей.",
                "Концепт-арт и Фэнтези", "Москва", 3500L, true, 18400L, 4.95, 28, now - 90 * day);

        User timur = makeSeedUser("u-timur", "Тимур Алиев", "timur_canvas", "timur@artsfera.ru", "artist123",
                "ARTIST", "#0EA5E9",
                "Пишу горные и морские пейзажи маслом мастихином и гуашью. Отправляю оригиналы на холсте по всей России и пишу картины по вашим фотографиям.",
                "Традиционная живопись", "Махачкала", 4500L, true, 32000L, 5.0, 19, now - 120 * day);

        User sofia = makeSeedUser("u-sofia", "Софья Лебедева", "sofia_watercolor", "sofia@artsfera.ru", "artist123",
                "ARTIST", "#10B981",
                "Акварелист и книжный график. Люблю тонкие лессировки, архитектуру старых улочек, ботаническую иллюстрацию и открытки на хлопковой бумаге.",
                "Акварель и Графика", "Санкт-Петербург", 2800L, true, 14200L, 4.9, 23, now - 75 * day);

        User daniil = makeSeedUser("u-daniil", "Даниил Кравцов", "daniil_draws", "daniil@artsfera.ru", "artist123",
                "ARTIST", "#8B5CF6",
                "Рисую выразительные портреты, персонажей для визуальных новелл, стримов и атмосферные аниме-фоны с тёплым светом.",
                "Портреты и Аниме", "Казань", 3000L, true, 21500L, 4.88, 34, now - 60 * day);

        User maksim = makeSeedUser("u-client", "Максим Волков", "maksim_v", "client@artsfera.ru", "client123",
                "CLIENT", "#334155",
                "Разработчик инди-игр и коллекционер современной иллюстрации. Ищу художников для оформления игровых локаций и постеров.",
                "Коллекционер / Инди-студия", "Екатеринбург", 0L, false, 35000L, 5.0, 5, now - 45 * day);

        User ekaterina = makeSeedUser("u-ekaterina", "Екатерина Орлова", "katya_books", "ekaterina@artsfera.ru", "client123",
                "CLIENT", "#F43F5E",
                "Арт-директор независимого книжного издательства. Заказываем обложки, форзацы и внутренние иллюстрации.",
                "Книжное издательство", "Москва", 0L, false, 50000L, 5.0, 8, now - 50 * day);

        for (User u : List.of(alina, timur, sofia, daniil, maksim, ekaterina)) {
            insertUserSql(u);
        }

        seedArt("art-1", alina.getId(), "Дух северного сияния",
                "Цифровая картина о полярном лисе-хранителе среди заснеженных сопок под изумрудным сполохом авроры.",
                "Концепт-арт и Фэнтези", "Procreate / Цифровая живопись", "4800 × 3600 px (300 DPI)",
                "/images/artworks/northern_lights_fox.jpg",
                List.of("фэнтези", "северное сияние", "лиса", "зима", "иллюстрация", "природа"),
                true, 4900L, List.of(maksim.getId(), ekaterina.getId(), sofia.getId(), daniil.getId()), 248, now - 6 * hour);

        seedArt("art-2", sofia.getId(), "Улочка после летнего дождя",
                "Традиционная акварель на 100% хлопковой бумаге Saunders Waterford 300 г/м². Мокрая брусчатка и отражения фонарей.",
                "Акварель", "Акварель на хлопковой бумаге, линер", "30 × 40 см (оригинал)",
                "/images/artworks/watercolor_old_town.jpg",
                List.of("акварель", "город", "архитектура", "дождь", "уют", "оригинал"),
                true, 6800L, List.of(maksim.getId(), alina.getId(), timur.getId()), 192, now - 14 * hour);

        seedArt("art-3", daniil.getId(), "Золотой час. Портрет в контровом свете",
                "Стилизованный цифровой портрет с выразительными пастозными мазками и контрастом тёплого контрового света.",
                "Портреты", "Photoshop / Цифровой импасто", "4000 × 5000 px",
                "/images/artworks/cyber_portrait.jpg",
                List.of("портрет", "персонаж", "свет", "цифровой арт", "на заказ"),
                false, 3500L, List.of(alina.getId(), ekaterina.getId(), maksim.getId(), timur.getId(), sofia.getId()), 315, now - 22 * hour);

        seedArt("art-4", timur.getId(), "Рассвет в горах Кавказа",
                "Авторская живопись маслом на льняном холсте с подрамником. Фактурная работа мастихином.",
                "Традиционная живопись", "Холст, масло, мастихин", "50 × 70 см",
                "/images/artworks/mountain_oil_canvas.jpg",
                List.of("горы", "масло", "пейзаж", "кавказ", "рассвет", "холст"),
                true, 12500L, List.of(maksim.getId(), sofia.getId(), alina.getId(), ekaterina.getId()), 284, now - 30 * hour);

        seedArt("art-5", alina.getId(), "Небесная цитадель архивариусов",
                "Концепт-арт парящего города-библиотеки среди закатных облаков.",
                "Концепт-арт и Фэнтези", "Цифровая живопись (Blender + Photoshop)", "5120 × 2880 px",
                "/images/artworks/sky_citadel_concept.jpg",
                List.of("концепт-арт", "фэнтези", "замок", "облака", "книжная обложка", "мир"),
                true, 6200L, List.of(ekaterina.getId(), maksim.getId(), daniil.getId()), 210, now - 2 * day);

        seedArt("art-6", sofia.getId(), "Гранатовая ветвь и певчая птица",
                "Камерная ботаническая иллюстрация тушью, пером и художественной гуашью на тонированной бумаге.",
                "Акварель", "Тушь, перо, гуашь на бумаге", "25 × 35 см",
                "/images/artworks/botanical_ink_study.jpg",
                List.of("ботаника", "графика", "тушь", "птица", "гранат", "иллюстрация"),
                true, 4200L, List.of(ekaterina.getId(), timur.getId()), 156, now - 3 * day);

        seedArt("art-7", daniil.getId(), "Осенний трамвай на закате",
                "Атмосферная фоновая иллюстрация в стилистике полнометражного аниме: багряные клёны и тёплый свет в окнах.",
                "Аниме и Персонажи", "Clip Studio Paint / Цифровая иллюстрация", "3840 × 2160 px (4K)",
                "/images/artworks/anime_autumn_train.jpg",
                List.of("аниме", "осень", "трамвай", "закат", "фон", "уют"),
                true, 4500L, List.of(maksim.getId(), alina.getId(), sofia.getId(), ekaterina.getId()), 340, now - 10 * hour);

        seedArt("art-8", timur.getId(), "Маяк у бирюзовой бухты",
                "Экспрессивный морской этюд художественной гуашью: белый маяк на скалистом мысе и морская волна.",
                "Традиционная живопись", "Художественная гуашь, плотная бумага", "35 × 45 см",
                "/images/artworks/sea_lighthouse_gouache.jpg",
                List.of("море", "маяк", "гуашь", "пейзаж", "волны", "живопись"),
                true, 5400L, List.of(sofia.getId(), daniil.getId(), maksim.getId()), 179, now - 40 * hour);

        db.execute("INSERT INTO comments (id, artwork_id, author_id, text, created_at) VALUES (?, ?, ?, ?, ?)",
                "c-1", "art-1", maksim.getId(), "Невероятная работа со светом! Северное сияние буквально светится с экрана.", now - 5 * hour);
        db.execute("INSERT INTO comments (id, artwork_id, author_id, text, created_at) VALUES (?, ?, ?, ?, ?)",
                "c-2", "art-1", sofia.getId(), "Очень нравится пластика лисы и переход от изумрудного к фиолетовому!", now - 3 * hour);
        db.execute("INSERT INTO comments (id, artwork_id, author_id, text, created_at) VALUES (?, ?, ?, ?, ?)",
                "c-3", "art-4", ekaterina.getId(), "Тимур, какая живая фактура мастихина! Настоящий воздух гор.", now - 20 * hour);

        Order awaiting = new Order();
        awaiting.setId("ord-1042");
        awaiting.setOrderNumber("AS-1042");
        awaiting.setType("CUSTOM_COMMISSION");
        awaiting.setArtworkId("art-1");
        awaiting.setClientId(maksim.getId());
        awaiting.setArtistId(alina.getId());
        awaiting.setTitle("Иллюстрация «Полярный хранитель» для обложки игры");
        awaiting.setDescription("Горизонтальная иллюстрация 3840×2160 px в стилистике «Духа северного сияния» со слоями для параллакса.");
        awaiting.setDeadlineDays(7);
        awaiting.setReferenceImageUrl("/images/artworks/northern_lights_fox.jpg");
        awaiting.setPrice(4500L);
        awaiting.setEscrowFee(225L);
        awaiting.setTotalAmount(4725L);
        awaiting.setStatus("AWAITING_PAYMENT");
        awaiting.setCreatedAt(now - 2 * hour);
        insertOrderSql(awaiting);

        Order delivered = new Order();
        delivered.setId("ord-1039");
        delivered.setOrderNumber("AS-1039");
        delivered.setType("CUSTOM_COMMISSION");
        delivered.setArtworkId("art-7");
        delivered.setClientId(maksim.getId());
        delivered.setArtistId(daniil.getId());
        delivered.setTitle("Аниме-фон «Вечерняя станция» в разрешении 4K");
        delivered.setDescription("Тёплый закатный фон с трамваем и осенними клёнами для экрана загрузки проекта.");
        delivered.setDeadlineDays(5);
        delivered.setDeliveredImageUrl("/images/artworks/anime_autumn_train.jpg");
        delivered.setDeliveryNote("Финальный рендер в 4K готов! Проработал блики на рельсах и тёплое свечение окон.");
        delivered.setPrice(3800L);
        delivered.setEscrowFee(190L);
        delivered.setTotalAmount(3990L);
        delivered.setStatus("DELIVERED");
        delivered.setPaymentMethod("CARD");
        delivered.setReceiptNumber("CHK-2026-8839");
        delivered.setPaidAt(now - 3 * day);
        delivered.setCreatedAt(now - 4 * day);
        insertOrderSql(delivered);

        PaymentReceipt r1039 = new PaymentReceipt();
        r1039.setId("rcp-1039");
        r1039.setReceiptNumber("CHK-2026-8839");
        r1039.setOrderId(delivered.getId());
        r1039.setOrderNumber(delivered.getOrderNumber());
        r1039.setOrderTitle(delivered.getTitle());
        r1039.setPayerId(maksim.getId());
        r1039.setPayerName(maksim.getName());
        r1039.setArtistId(daniil.getId());
        r1039.setArtistName(daniil.getName());
        r1039.setItemPrice(3800L);
        r1039.setEscrowFee(190L);
        r1039.setTotalPaid(3990L);
        r1039.setPaymentMethod("CARD");
        r1039.setCardBrand("МИР");
        r1039.setMaskedAccount("МИР •••• 4402");
        r1039.setEscrowStatus("HELD_IN_ESCROW");
        r1039.setCreatedAt(now - 3 * day);
        insertReceiptSql(r1039);

        insertMsgSql("m-1", maksim.getId(), alina.getId(),
                "Здравствуйте, Алина! Увидел вашу работу «Дух северного сияния» — восхитительная атмосфера! Открыты ли вы для заказа обложки?",
                "", "art-1", "", true, now - 4 * hour);
        insertMsgSql("m-2", alina.getId(), maksim.getId(),
                "Добрый день, Максим! Спасибо за тёплые слова! Да, с радостью возьмусь за обложку.",
                "", "art-1", "", true, now - 3 * hour);
        insertMsgSql("m-3", maksim.getId(), alina.getId(),
                "Отлично! Оформил заказ #AS-1042 на 4 500 ₽ через Безопасную сделку.",
                "", "art-1", awaiting.getId(), false, now - 2 * hour);
    }

    private User makeSeedUser(String id, String name, String username, String email, String rawPassword,
                              String role, String color, String bio, String spec, String city,
                              long minPrice, boolean open, long wallet, double rating, int reviews, long createdAt) {
        User u = new User();
        u.setId(id);
        u.setName(name);
        u.setUsername(username);
        u.setEmail(email.toLowerCase(Locale.ROOT));
        String salt = SecurityCrypto.generateSalt();
        u.setPasswordSalt(salt);
        u.setPasswordHash(SecurityCrypto.hashPassword(rawPassword, salt));
        u.setEmailVerified(true);
        u.setRole(role);
        u.setAvatarColor(color);
        u.setAvatarUrl("");
        u.setBio(bio);
        u.setSpecialization(spec);
        u.setCity(city);
        u.setMinCommissionPrice(minPrice);
        u.setAcceptingCommissions(open);
        u.setWalletBalance(wallet);
        u.setRating(rating);
        u.setReviewsCount(reviews);
        u.setCreatedAt(createdAt);
        return u;
    }

    private void seedArt(String id, String artistId, String title, String desc, String category,
                         String technique, String dims, String img, List<String> tags,
                         boolean forSale, long price, List<String> likedBy, int views, long createdAt) {
        Artwork a = new Artwork();
        a.setId(id);
        a.setArtistId(artistId);
        a.setTitle(title);
        a.setDescription(desc);
        a.setCategory(category);
        a.setTechnique(technique);
        a.setDimensions(dims);
        a.setImageUrl(img);
        a.setTags(new ArrayList<>(tags));
        a.setForSale(forSale);
        a.setPrice(price);
        a.setSold(false);
        a.setLikedByUserIds(new ArrayList<>(likedBy));
        a.setViews(views);
        a.setCreatedAt(createdAt);
        insertArtworkSql(a);
    }

    private void insertMsgSql(String id, String senderId, String recipientId, String text,
                              String attachmentUrl, String artworkId, String orderId, boolean read, long createdAt) {
        db.execute("""
                INSERT INTO messages (
                    id, conversation_key, sender_id, recipient_id, text,
                    attachment_url, related_artwork_id, related_order_id, is_read, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                id, Message.buildConversationKey(senderId, recipientId), senderId, recipientId,
                text, attachmentUrl, artworkId, orderId, read ? 1 : 0, createdAt);
    }

    // ==================== СЕССИИ В БАЗЕ ДАННЫХ ====================

    public synchronized String createSession(User user) {
        String token = SecurityCrypto.issueToken(user.getId(), user.getRole());
        long now = System.currentTimeMillis();
        long expiresAt = now + SESSION_TTL_MS;
        db.execute("""
                INSERT OR REPLACE INTO sessions (token, user_id, created_at, last_seen_at, expires_at, revoked)
                VALUES (?, ?, ?, ?, ?, 0)
                """,
                token, user.getId(), now, now, expiresAt);
        return token;
    }

    public synchronized User getUserBySessionToken(String token) {
        if (token == null || token.isBlank()) return null;
        long now = System.currentTimeMillis();
        Map<String, Object> sessionMeta = db.queryOne("SELECT user_id, revoked, expires_at FROM sessions WHERE token = ?", token);
        if (sessionMeta != null) {
            if (JsonCodec.getInt(sessionMeta, "revoked", 0) != 0
                    || JsonCodec.getLong(sessionMeta, "expires_at", 0L) <= now) {
                return null;
            }
            User u = getUserById(JsonCodec.getString(sessionMeta, "user_id", ""));
            if (u != null) {
                // Sliding expiration: активная сессия продлевается ещё на 30 дней при каждом запросе.
                db.execute("UPDATE sessions SET last_seen_at = ?, expires_at = ? WHERE token = ?",
                        now, now + SESSION_TTL_MS, token);
                return u;
            }
            return null;
        }

        // Резервная проверка подписанного HMAC-токена (сохраняет вход для токенов до обновления БД)
        String verifiedUserId = SecurityCrypto.verifyTokenAndGetUserId(token);
        if (verifiedUserId != null) {
            User u = getUserById(verifiedUserId);
            if (u != null) {
                db.execute("""
                        INSERT OR IGNORE INTO sessions (token, user_id, created_at, last_seen_at, expires_at, revoked)
                        VALUES (?, ?, ?, ?, ?, 0)
                        """, token, u.getId(), now, now, now + SESSION_TTL_MS);
                return u;
            }
        }
        return null;
    }

    public synchronized void revokeSession(String token) {
        if (token == null || token.isBlank()) return;
        db.execute("UPDATE sessions SET revoked = 1 WHERE token = ?", token);
    }

    // ==================== РЕГИСТРАЦИЯ С ПОДТВЕРЖДЕНИЕМ ПОЧТЫ ПО КОДУ ====================

    public synchronized Map<String, Object> startRegistration(Map<String, Object> body) {
        String name = JsonCodec.getString(body, "name", "").trim();
        String rawUsername = JsonCodec.getString(body, "username", "").trim();
        String email = JsonCodec.getString(body, "email", "").trim().toLowerCase(Locale.ROOT);
        String password = JsonCodec.getString(body, "password", "");
        String role = "ARTIST".equalsIgnoreCase(JsonCodec.getString(body, "role", "CLIENT")) ? "ARTIST" : "CLIENT";
        String specialization = JsonCodec.getString(body, "specialization", "").trim();
        String city = JsonCodec.getString(body, "city", "").trim();
        String bio = JsonCodec.getString(body, "bio", "").trim();
        long minPrice = JsonCodec.getLong(body, "minCommissionPrice", 2500L);

        validateRegistrationInputs(name, email, password);
        String normUsername = normalizeUsername(rawUsername, email);

        // Проверяем уникальность email и username в таблице users
        for (Map<String, Object> existing : db.query("SELECT email, username FROM users")) {
            String exEmail = JsonCodec.getString(existing, "email", "");
            String exUser = JsonCodec.getString(existing, "username", "");
            if (exEmail.equalsIgnoreCase(email)) {
                throw new IllegalArgumentException("Аккаунт с почтой " + email + " уже существует. Пожалуйста, перейдите на вкладку «Вход»!");
            }
            if (!rawUsername.isEmpty() && exUser.toLowerCase(RU).equals(normUsername.toLowerCase(RU))) {
                throw new IllegalArgumentException("Логин «" + normUsername + "» уже занят. Выберите другой логин.");
            }
            if (exUser.toLowerCase(RU).equals(normUsername.toLowerCase(RU))) {
                normUsername = normUsername + "_" + (100 + (int) (Math.random() * 899));
            }
        }

        String salt = SecurityCrypto.generateSalt();
        String passwordHash = SecurityCrypto.hashPassword(password, salt);

        Map<String, Object> pendingUser = new LinkedHashMap<>();
        pendingUser.put("name", name);
        pendingUser.put("username", normUsername);
        pendingUser.put("email", email);
        pendingUser.put("passwordSalt", salt);
        pendingUser.put("passwordHash", passwordHash);
        pendingUser.put("role", role);
        pendingUser.put("specialization", specialization);
        pendingUser.put("city", city);
        pendingUser.put("bio", bio);
        pendingUser.put("minCommissionPrice", minPrice);

        EmailCodeService.MailDispatchResult dispatch = EmailCodeService.dispatchVerificationCode(email, name);
        String verId = "ver-" + UUID.randomUUID().toString().substring(0, 10);
        long now = System.currentTimeMillis();
        long expiresAt = now + VERIFY_CODE_TTL_MS;

        db.execute("DELETE FROM email_verifications WHERE LOWER(email) = LOWER(?) AND verified = 0", email);
        db.execute("""
                INSERT INTO email_verifications (
                    id, email, code, purpose, pending_payload_json, attempts, verified, expires_at, created_at
                ) VALUES (?, ?, ?, 'REGISTER', ?, 0, 0, ?, ?)
                """,
                verId, email, dispatch.code(), JsonCodec.stringify(pendingUser), expiresAt, now);

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("verificationRequired", true);
        res.put("verificationId", verId);
        res.put("email", email);
        res.put("username", normUsername);
        res.put("expiresAt", expiresAt);
        res.put("deliveryMode", dispatch.deliveryMode());
        res.put("mailPreview", dispatch.mailPreview());
        return res;
    }

    public synchronized User verifyRegistrationCode(String verificationId, String email, String rawCode) {
        String code = rawCode == null ? "" : rawCode.replaceAll("[^0-9]", "");
        if (code.length() != 6) {
            throw new IllegalArgumentException("Введите 6-значный цифровой код подтверждения");
        }

        Map<String, Object> verRow = null;
        if (verificationId != null && !verificationId.isBlank()) {
            verRow = db.queryOne("SELECT * FROM email_verifications WHERE id = ?", verificationId.trim());
        }
        if (verRow == null && email != null && !email.isBlank()) {
            verRow = db.queryOne("""
                    SELECT * FROM email_verifications
                    WHERE LOWER(email) = LOWER(?) AND verified = 0
                    ORDER BY created_at DESC LIMIT 1
                    """, email.trim());
        }
        if (verRow == null) {
            throw new IllegalArgumentException("Сессия подтверждения не найдена. Запросите новый код.");
        }
        if (JsonCodec.getInt(verRow, "verified", 0) != 0) {
            throw new IllegalArgumentException("Этот код уже был использован. Войдите в аккаунт.");
        }

        String verId = JsonCodec.getString(verRow, "id", "");
        long expiresAt = JsonCodec.getLong(verRow, "expires_at", 0L);
        int attempts = JsonCodec.getInt(verRow, "attempts", 0);

        if (System.currentTimeMillis() > expiresAt) {
            throw new IllegalArgumentException("Срок действия кода истёк. Нажмите «Отправить код повторно».");
        }
        if (attempts >= 6) {
            throw new IllegalArgumentException("Превышено число попыток ввода. Нажмите «Отправить код повторно».");
        }

        String expectedCode = JsonCodec.getString(verRow, "code", "");
        if (!expectedCode.equals(code)) {
            db.execute("UPDATE email_verifications SET attempts = attempts + 1 WHERE id = ?", verId);
            throw new IllegalArgumentException("Неверный код подтверждения. Проверьте 6 цифр в письме.");
        }

        Map<String, Object> pending = JsonCodec.parseObject(JsonCodec.getString(verRow, "pending_payload_json", "{}"));
        String targetEmail = JsonCodec.getString(pending, "email", "");

        // Если за это время аккаунт уже создали — просто вернём его
        Map<String, Object> already = db.queryOne("SELECT * FROM users WHERE LOWER(email) = LOWER(?)", targetEmail);
        if (already != null) {
            db.execute("UPDATE email_verifications SET verified = 1 WHERE id = ?", verId);
            return User.fromSqlRow(already);
        }

        User created = db.inTransaction(() -> {
            db.execute("UPDATE email_verifications SET verified = 1 WHERE id = ?", verId);
            User u = buildNewUserEntity(
                    JsonCodec.getString(pending, "name", ""),
                    JsonCodec.getString(pending, "username", ""),
                    targetEmail,
                    JsonCodec.getString(pending, "passwordSalt", ""),
                    JsonCodec.getString(pending, "passwordHash", ""),
                    JsonCodec.getString(pending, "role", "CLIENT"),
                    JsonCodec.getString(pending, "specialization", ""),
                    JsonCodec.getString(pending, "city", ""),
                    JsonCodec.getString(pending, "bio", ""),
                    JsonCodec.getLong(pending, "minCommissionPrice", 2500L),
                    true
            );
            insertUserSql(u);
            if (u.getWalletBalance() > 0) {
                insertWalletTxSql(u.getId(), "TOPUP", u.getWalletBalance(), "Приветственный демо-бонус при регистрации");
            }
            return u;
        });

        rebuildSearchIndexFromSql();
        return created;
    }

    public synchronized Map<String, Object> resendVerificationCode(String verificationId, String email) {
        Map<String, Object> verRow = null;
        if (verificationId != null && !verificationId.isBlank()) {
            verRow = db.queryOne("SELECT * FROM email_verifications WHERE id = ? AND verified = 0", verificationId.trim());
        }
        if (verRow == null && email != null && !email.isBlank()) {
            verRow = db.queryOne("SELECT * FROM email_verifications WHERE LOWER(email) = LOWER(?) AND verified = 0 ORDER BY created_at DESC LIMIT 1", email.trim());
        }
        if (verRow == null) {
            throw new IllegalArgumentException("Не найдена ожидающая подтверждения регистрация. Заполните форму заново.");
        }

        String verId = JsonCodec.getString(verRow, "id", "");
        Map<String, Object> pending = JsonCodec.parseObject(JsonCodec.getString(verRow, "pending_payload_json", "{}"));
        String targetEmail = JsonCodec.getString(pending, "email", email);
        String targetName = JsonCodec.getString(pending, "name", "Пользователь");

        EmailCodeService.MailDispatchResult dispatch = EmailCodeService.dispatchVerificationCode(targetEmail, targetName);
        long expiresAt = System.currentTimeMillis() + VERIFY_CODE_TTL_MS;
        db.execute("UPDATE email_verifications SET code = ?, attempts = 0, expires_at = ? WHERE id = ?",
                dispatch.code(), expiresAt, verId);

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("verificationId", verId);
        res.put("email", targetEmail);
        res.put("expiresAt", expiresAt);
        res.put("deliveryMode", dispatch.deliveryMode());
        res.put("mailPreview", dispatch.mailPreview());
        return res;
    }

    /**
     * Прямая программная регистрация (используется в модульных тестах).
     */
    public synchronized User registerUser(String name, String username, String email, String password,
                                          String role, String specialization, String city, String bio, long minCommissionPrice) {
        validateRegistrationInputs(name, email, password);
        String normEmail = email.trim().toLowerCase(Locale.ROOT);
        String normUsername = normalizeUsername(username, normEmail);

        for (Map<String, Object> existing : db.query("SELECT email, username FROM users")) {
            if (JsonCodec.getString(existing, "email", "").equalsIgnoreCase(normEmail)) {
                throw new IllegalArgumentException("Пользователь с таким email уже зарегистрирован");
            }
            if (JsonCodec.getString(existing, "username", "").toLowerCase(RU).equals(normUsername.toLowerCase(RU))) {
                normUsername = normUsername + "_" + (100 + (int) (Math.random() * 899));
            }
        }

        final String finalUsername = normUsername;
        String salt = SecurityCrypto.generateSalt();
        String hash = SecurityCrypto.hashPassword(password, salt);
        User u = db.inTransaction(() -> {
            User created = buildNewUserEntity(name, finalUsername, normEmail, salt, hash,
                    role, specialization, city, bio, minCommissionPrice, true);
            insertUserSql(created);
            if (created.getWalletBalance() > 0) {
                insertWalletTxSql(created.getId(), "TOPUP", created.getWalletBalance(), "Приветственный демо-бонус");
            }
            return created;
        });
        rebuildSearchIndexFromSql();
        return u;
    }

    private void validateRegistrationInputs(String name, String email, String password) {
        if (name == null || name.trim().length() < 2) {
            throw new IllegalArgumentException("Имя или псевдоним должны содержать не менее 2 символов");
        }
        if (email == null || !email.contains("@") || !email.contains(".") || email.trim().length() < 5) {
            throw new IllegalArgumentException("Укажите корректный адрес электронной почты (например, name@mail.ru)");
        }
        if (password == null || password.length() < 6) {
            throw new IllegalArgumentException("Пароль должен содержать не менее 6 символов");
        }
    }

    private String normalizeUsername(String username, String email) {
        String candidate = (username == null || username.isBlank())
                ? email.substring(0, email.indexOf('@'))
                : username.trim();
        if (candidate.startsWith("@")) {
            candidate = candidate.substring(1).trim();
        }
        String cleaned = candidate.replaceAll("[^a-zA-Z0-9_а-яА-ЯёЁ.-]", "_");
        if (cleaned.length() < 2) {
            cleaned = "user_" + (1000 + (int) (Math.random() * 8999));
        }
        return cleaned;
    }

    private User buildNewUserEntity(String name, String normUsername, String normEmail,
                                    String salt, String passwordHash, String role,
                                    String specialization, String city, String bio,
                                    long minCommissionPrice, boolean verified) {
        String normalizedRole = "ARTIST".equalsIgnoreCase(role) ? "ARTIST" : "CLIENT";
        User u = new User();
        u.setId("u-" + UUID.randomUUID().toString().substring(0, 8));
        u.setName(name.trim());
        u.setUsername(normUsername);
        u.setEmail(normEmail);
        u.setPasswordSalt(salt);
        u.setPasswordHash(passwordHash);
        u.setEmailVerified(verified);
        u.setRole(normalizedRole);
        u.setAvatarColor(AVATAR_COLORS[Math.abs(u.getId().hashCode()) % AVATAR_COLORS.length]);
        u.setAvatarUrl("");
        u.setBio(bio != null ? bio.trim() : "");
        u.setSpecialization(specialization != null && !specialization.isBlank()
                ? specialization.trim()
                : ("ARTIST".equals(normalizedRole) ? "Цифровая иллюстрация" : "Ценитель искусства"));
        u.setCity(city != null ? city.trim() : "");
        u.setMinCommissionPrice("ARTIST".equals(normalizedRole) ? Math.max(500L, minCommissionPrice) : 0L);
        u.setAcceptingCommissions("ARTIST".equals(normalizedRole));
        u.setWalletBalance("CLIENT".equals(normalizedRole) ? 15000L : 0L);
        u.setRating(5.0);
        u.setReviewsCount(0);
        u.setCreatedAt(System.currentTimeMillis());
        return u;
    }

    /**
     * Универсальная аутентификация: находит созданный аккаунт по Email, по Логину (@username)
     * ИЛИ по Имени/Псевдониму (с полным учётом регистра русских и латинских букв!).
     */
    public synchronized User authenticate(String identifier, String password) {
        if (identifier == null || identifier.isBlank() || password == null || password.isEmpty()) {
            throw new IllegalArgumentException("Введите email / логин / имя и пароль");
        }
        String cleanKey = identifier.trim();
        String withoutAt = cleanKey.startsWith("@") ? cleanKey.substring(1).trim() : cleanKey;
        String keyLowerRu = cleanKey.toLowerCase(RU);
        String withoutAtLowerRu = withoutAt.toLowerCase(RU);

        List<User> matchedUsers = new ArrayList<>();
        for (Map<String, Object> row : db.query("SELECT * FROM users")) {
            User u = User.fromSqlRow(row);
            boolean emailMatch = u.getEmail().toLowerCase(RU).equals(keyLowerRu);
            boolean usernameMatch = u.getUsername().toLowerCase(RU).equals(withoutAtLowerRu);
            boolean nameMatch = u.getName().trim().toLowerCase(RU).equals(keyLowerRu);
            if (emailMatch || usernameMatch || nameMatch) {
                // Приоритет точному совпадению email/username в начале списка
                if (emailMatch || usernameMatch) {
                    matchedUsers.add(0, u);
                } else {
                    matchedUsers.add(u);
                }
            }
        }

        if (!matchedUsers.isEmpty()) {
            for (User candidate : matchedUsers) {
                if (SecurityCrypto.verifyPassword(password, candidate.getPasswordSalt(), candidate.getPasswordHash())) {
                    return candidate;
                }
            }
            throw new IllegalArgumentException("Неверный пароль. Проверьте раскладку клавиатуры или нажмите на значок 👁 в поле пароля.");
        }

        // Проверяем, возможно аккаунт создан и ждёт подтверждения почты по 6-значному коду!
        List<Map<String, Object>> pendingRows = db.query(
                "SELECT * FROM email_verifications WHERE verified = 0 ORDER BY created_at DESC"
        );
        for (Map<String, Object> pr : pendingRows) {
            Map<String, Object> pending = JsonCodec.parseObject(JsonCodec.getString(pr, "pending_payload_json", "{}"));
            String pEmail = JsonCodec.getString(pending, "email", "").toLowerCase(RU);
            String pUser = JsonCodec.getString(pending, "username", "").toLowerCase(RU);
            String pName = JsonCodec.getString(pending, "name", "").trim().toLowerCase(RU);
            if (pEmail.equals(keyLowerRu) || pUser.equals(withoutAtLowerRu) || pName.equals(keyLowerRu)) {
                String verId = JsonCodec.getString(pr, "id", "");
                Map<String, Object> resent = resendVerificationCode(verId, pEmail);
                @SuppressWarnings("unchecked")
                Map<String, Object> preview = (Map<String, Object>) resent.get("mailPreview");
                throw new PendingVerificationException(
                        "Аккаунт найден, осталось ввести 6-значный код подтверждения почты! Мы отправили свежий код.",
                        verId, JsonCodec.getString(pending, "email", ""), preview
                );
            }
        }

        throw new IllegalArgumentException("Аккаунт «" + cleanKey + "» не найден. Проверьте введённый email/логин или зарегистрируйтесь.");
    }

    public synchronized User getDemoUser(String roleType) {
        if ("artist".equalsIgnoreCase(roleType)) {
            Map<String, Object> r = db.queryOne("SELECT * FROM users WHERE id = 'u-alina'");
            if (r == null) r = db.queryOne("SELECT * FROM users WHERE role = 'ARTIST' LIMIT 1");
            return User.fromSqlRow(r);
        } else {
            Map<String, Object> r = db.queryOne("SELECT * FROM users WHERE id = 'u-client'");
            if (r == null) r = db.queryOne("SELECT * FROM users WHERE role = 'CLIENT' LIMIT 1");
            return User.fromSqlRow(r);
        }
    }

    public synchronized User getUserById(String userId) {
        if (userId == null || userId.isBlank()) return null;
        return User.fromSqlRow(db.queryOne("SELECT * FROM users WHERE id = ?", userId));
    }

    public synchronized User updateProfile(String userId, Map<String, Object> body) {
        User u = getUserById(userId);
        if (u == null) throw new IllegalArgumentException("Пользователь не найден");

        if (body.containsKey("name")) {
            String n = JsonCodec.getString(body, "name", "").trim();
            if (n.length() >= 2) u.setName(n);
        }
        if (body.containsKey("username")) {
            String newUsername = normalizeUsername(JsonCodec.getString(body, "username", ""), u.getEmail());
            Map<String, Object> conflict = db.queryOne(
                    "SELECT id FROM users WHERE LOWER(username) = LOWER(?) AND id <> ?", newUsername, userId);
            if (conflict != null) {
                throw new IllegalArgumentException("Логин «" + newUsername + "» уже занят другим пользователем");
            }
            u.setUsername(newUsername);
        }
        if (body.containsKey("bio")) u.setBio(JsonCodec.getString(body, "bio", "").trim());
        if (body.containsKey("specialization")) u.setSpecialization(JsonCodec.getString(body, "specialization", "").trim());
        if (body.containsKey("city")) u.setCity(JsonCodec.getString(body, "city", "").trim());
        if (body.containsKey("avatarUrl")) u.setAvatarUrl(JsonCodec.getString(body, "avatarUrl", "").trim());
        if (body.containsKey("minCommissionPrice")) {
            u.setMinCommissionPrice(Math.max(0L, JsonCodec.getLong(body, "minCommissionPrice", u.getMinCommissionPrice())));
        }
        if (body.containsKey("acceptingCommissions")) {
            u.setAcceptingCommissions(JsonCodec.getBoolean(body, "acceptingCommissions", u.isAcceptingCommissions()));
        }

        db.execute("""
                UPDATE users
                SET name = ?, username = ?, bio = ?, specialization = ?, city = ?,
                    avatar_url = ?, min_commission_price = ?, accepting_commissions = ?
                WHERE id = ?
                """,
                u.getName(), u.getUsername(), u.getBio(), u.getSpecialization(), u.getCity(),
                u.getAvatarUrl(), u.getMinCommissionPrice(), u.isAcceptingCommissions() ? 1 : 0, userId);

        rebuildSearchIndexFromSql();
        return getUserById(userId);
    }

    public synchronized User adjustWallet(String userId, long deltaAmount) {
        String txType = deltaAmount >= 0 ? "TOPUP" : "PAYOUT";
        String desc = deltaAmount >= 0 ? "Пополнение кошелька ArtСфера" : "Вывод средств на банковскую карту";
        return adjustWalletWithLog(userId, deltaAmount, txType, desc);
    }

    public synchronized User adjustWalletWithLog(String userId, long deltaAmount, String txType, String description) {
        return db.inTransaction(() -> {
            User u = getUserById(userId);
            if (u == null) throw new IllegalArgumentException("Пользователь не найден");
            long next = u.getWalletBalance() + deltaAmount;
            if (next < 0) {
                throw new IllegalArgumentException("Недостаточно средств на балансе кошелька");
            }
            db.execute("UPDATE users SET wallet_balance = ? WHERE id = ?", next, userId);
            insertWalletTxSql(userId, txType, deltaAmount, description);
            return getUserById(userId);
        });
    }

    public synchronized List<Map<String, Object>> getWalletTransactions(String userId) {
        return db.query("""
                SELECT id, tx_type AS type, amount, description, created_at AS createdAt
                FROM wallet_transactions
                WHERE user_id = ?
                ORDER BY created_at DESC
                LIMIT 25
                """, userId);
    }

    // ==================== ГАЛЕРЕЯ РИСУНКОВ (SQL) ====================

    public synchronized List<Map<String, Object>> queryArtworks(String query, String category, String artistId,
                                                                boolean onlyForSale, boolean likedOnly,
                                                                String sortBy, String currentUserId) {
        List<Artwork> all = loadAllArtworksFromSql();
        Map<String, User> usersMap = loadAllUsersMapFromSql();

        List<Artwork> filtered = new ArrayList<>();
        for (Artwork a : all) {
            if (category != null && !category.isBlank() && !"all".equalsIgnoreCase(category)) {
                if (!a.getCategory().equalsIgnoreCase(category.trim())) continue;
            }
            if (artistId != null && !artistId.isBlank()) {
                if (!a.getArtistId().equals(artistId)) continue;
            }
            if (onlyForSale && (!a.isForSale() || a.isSold())) continue;
            if (likedOnly && (currentUserId == null || !a.getLikedByUserIds().contains(currentUserId))) continue;
            filtered.add(a);
        }

        List<Artwork> searched = (query != null && !query.isBlank())
                ? searchEngine.search(query, filtered, usersMap)
                : filtered;

        List<Artwork> ordered = (query != null && !query.isBlank() && (sortBy == null || "recommended".equalsIgnoreCase(sortBy)))
                ? searched
                : ArtworkSorter.sortArtworks(searched, sortBy);

        Map<String, Integer> commentCounts = countCommentsByArtworkSql();
        List<Map<String, Object>> result = new ArrayList<>(ordered.size());
        for (Artwork a : ordered) {
            result.add(a.toApiMap(usersMap.get(a.getArtistId()), currentUserId, commentCounts.getOrDefault(a.getId(), 0)));
        }
        return result;
    }

    public synchronized List<String> suggestSearchTerms(String prefix) {
        return searchEngine.suggest(prefix, 7);
    }

    public synchronized Map<String, Object> getArtworkDetail(String artworkId, String currentUserId) {
        Map<String, Object> row = db.queryOne("SELECT * FROM artworks WHERE id = ?", artworkId);
        if (row == null) throw new IllegalArgumentException("Рисунок не найден");

        db.execute("UPDATE artworks SET views = views + 1 WHERE id = ?", artworkId);
        row = db.queryOne("SELECT * FROM artworks WHERE id = ?", artworkId);

        List<String> likedUsers = new ArrayList<>();
        for (Map<String, Object> lr : db.query("SELECT user_id FROM artwork_likes WHERE artwork_id = ?", artworkId)) {
            likedUsers.add(JsonCodec.getString(lr, "user_id", ""));
        }
        Artwork art = artworkFromSqlRow(row, likedUsers);
        Map<String, User> usersMap = loadAllUsersMapFromSql();

        List<Map<String, Object>> commentRows = db.query("""
                SELECT c.id, c.artwork_id AS artworkId, c.author_id AS authorId,
                       u.name AS authorName, u.role AS authorRole, u.avatar_color AS authorAvatarColor,
                       c.text, c.created_at AS createdAt
                FROM comments c
                JOIN users u ON u.id = c.author_id
                WHERE c.artwork_id = ?
                ORDER BY c.created_at DESC
                """, artworkId);

        List<Artwork> similarList = RecommendationEngine.findSimilar(art, loadAllArtworksFromSql(), 3);
        Map<String, Integer> commentCounts = countCommentsByArtworkSql();
        List<Map<String, Object>> similarMaps = new ArrayList<>();
        for (Artwork sim : similarList) {
            similarMaps.add(sim.toApiMap(usersMap.get(sim.getArtistId()), currentUserId, commentCounts.getOrDefault(sim.getId(), 0)));
        }

        Map<String, Object> res = art.toApiMap(usersMap.get(art.getArtistId()), currentUserId, commentRows.size());
        res.put("comments", commentRows);
        res.put("similar", similarMaps);
        return res;
    }

    public synchronized Map<String, Object> createArtwork(String artistId, Map<String, Object> body) {
        User artist = getUserById(artistId);
        if (artist == null) throw new IllegalArgumentException("Необходима авторизация");

        String title = JsonCodec.getString(body, "title", "").trim();
        String imageUrl = JsonCodec.getString(body, "imageUrl", "").trim();
        if (title.length() < 2) {
            throw new IllegalArgumentException("Введите название рисунка (минимум 2 символа)");
        }
        if (imageUrl.isEmpty()) {
            throw new IllegalArgumentException("Загрузите изображение или нарисуйте эскиз на холсте");
        }

        Artwork art = db.inTransaction(() -> {
            if (!"ARTIST".equals(artist.getRole())) {
                long minP = artist.getMinCommissionPrice() > 0 ? artist.getMinCommissionPrice() : 2500L;
                db.execute("UPDATE users SET role = 'ARTIST', accepting_commissions = 1, min_commission_price = ? WHERE id = ?",
                        minP, artistId);
            }
            Artwork a = new Artwork();
            a.setId("art-" + UUID.randomUUID().toString().substring(0, 8));
            a.setArtistId(artistId);
            a.setTitle(title);
            a.setDescription(JsonCodec.getString(body, "description", "").trim());
            a.setCategory(JsonCodec.getString(body, "category", "Цифровая живопись").trim());
            a.setTechnique(JsonCodec.getString(body, "technique", "Цифровая иллюстрация").trim());
            a.setDimensions(JsonCodec.getString(body, "dimensions", "4000 × 3000 px").trim());
            a.setImageUrl(imageUrl);
            a.setTags(JsonCodec.getStringList(body, "tags"));
            boolean forSale = JsonCodec.getBoolean(body, "forSale", false);
            long price = Math.max(0L, JsonCodec.getLong(body, "price", 0L));
            a.setForSale(forSale && price > 0);
            a.setPrice(price);
            a.setSold(false);
            a.setViews(1);
            a.setCreatedAt(System.currentTimeMillis());
            insertArtworkSql(a);
            return a;
        });

        rebuildSearchIndexFromSql();
        return art.toApiMap(getUserById(artistId), artistId, 0);
    }

    public synchronized void deleteArtwork(String artworkId, String userId) {
        Map<String, Object> row = db.queryOne("SELECT artist_id FROM artworks WHERE id = ?", artworkId);
        if (row == null) throw new IllegalArgumentException("Работа не найдена");
        if (!userId.equals(JsonCodec.getString(row, "artist_id", ""))) {
            throw new IllegalArgumentException("Вы можете удалять только собственные публикации");
        }
        db.inTransactionVoid(() -> {
            db.execute("DELETE FROM artwork_likes WHERE artwork_id = ?", artworkId);
            db.execute("DELETE FROM comments WHERE artwork_id = ?", artworkId);
            db.execute("DELETE FROM artworks WHERE id = ?", artworkId);
        });
        rebuildSearchIndexFromSql();
    }

    public synchronized Map<String, Object> toggleLike(String artworkId, String userId) {
        if (db.queryOne("SELECT id FROM artworks WHERE id = ?", artworkId) == null) {
            throw new IllegalArgumentException("Рисунок не найден");
        }
        boolean liked = db.inTransaction(() -> {
            Map<String, Object> existing = db.queryOne(
                    "SELECT 1 AS x FROM artwork_likes WHERE artwork_id = ? AND user_id = ?", artworkId, userId);
            if (existing != null) {
                db.execute("DELETE FROM artwork_likes WHERE artwork_id = ? AND user_id = ?", artworkId, userId);
                return false;
            } else {
                db.execute("INSERT INTO artwork_likes (artwork_id, user_id, created_at) VALUES (?, ?, ?)",
                        artworkId, userId, System.currentTimeMillis());
                return true;
            }
        });
        Map<String, Object> cntRow = db.queryOne("SELECT COUNT(*) AS cnt FROM artwork_likes WHERE artwork_id = ?", artworkId);
        int cnt = cntRow != null ? JsonCodec.getInt(cntRow, "cnt", 0) : 0;

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("artworkId", artworkId);
        res.put("likedByMe", liked);
        res.put("likesCount", cnt);
        return res;
    }

    public synchronized Map<String, Object> addComment(String artworkId, String userId, String text) {
        if (db.queryOne("SELECT id FROM artworks WHERE id = ?", artworkId) == null) {
            throw new IllegalArgumentException("Рисунок не найден");
        }
        User author = getUserById(userId);
        if (author == null) throw new IllegalArgumentException("Пользователь не найден");
        if (text == null || text.trim().isEmpty()) {
            throw new IllegalArgumentException("Текст комментария не может быть пустым");
        }

        String cid = "c-" + UUID.randomUUID().toString().substring(0, 8);
        long now = System.currentTimeMillis();
        db.execute("INSERT INTO comments (id, artwork_id, author_id, text, created_at) VALUES (?, ?, ?, ?, ?)",
                cid, artworkId, userId, text.trim(), now);

        Comment c = new Comment();
        c.setId(cid);
        c.setArtworkId(artworkId);
        c.setAuthorId(userId);
        c.setAuthorName(author.getName());
        c.setAuthorRole(author.getRole());
        c.setAuthorAvatarColor(author.getAvatarColor());
        c.setText(text.trim());
        c.setCreatedAt(now);
        return c.toMap();
    }

    private Map<String, Integer> countCommentsByArtworkSql() {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (Map<String, Object> r : db.query("SELECT artwork_id, COUNT(*) AS cnt FROM comments GROUP BY artwork_id")) {
            counts.put(JsonCodec.getString(r, "artwork_id", ""), JsonCodec.getInt(r, "cnt", 0));
        }
        return counts;
    }

    // ==================== ХУДОЖНИКИ (SQL) ====================

    public synchronized List<Map<String, Object>> listArtists(String search, boolean onlyOpen) {
        String q = search == null ? "" : search.trim().toLowerCase(RU);
        List<Artwork> allArtworks = loadAllArtworksFromSql();
        Map<String, Integer> commentCounts = countCommentsByArtworkSql();
        List<Map<String, Object>> result = new ArrayList<>();

        for (Map<String, Object> row : db.query("SELECT * FROM users WHERE role = 'ARTIST' ORDER BY rating DESC, reviews_count DESC")) {
            User u = User.fromSqlRow(row);
            if (onlyOpen && !u.isAcceptingCommissions()) continue;
            if (!q.isEmpty()) {
                boolean matches = u.getName().toLowerCase(RU).contains(q)
                        || u.getUsername().toLowerCase(RU).contains(q)
                        || u.getSpecialization().toLowerCase(RU).contains(q)
                        || u.getBio().toLowerCase(RU).contains(q)
                        || u.getCity().toLowerCase(RU).contains(q);
                if (!matches) continue;
            }

            Map<String, Object> card = u.toPublicMap();
            List<Map<String, Object>> samples = new ArrayList<>();
            int totalWorks = 0;
            int totalLikes = 0;
            for (Artwork a : allArtworks) {
                if (u.getId().equals(a.getArtistId())) {
                    totalWorks++;
                    totalLikes += a.getLikedByUserIds().size();
                    if (samples.size() < 3) {
                        samples.add(a.toApiMap(null, null, commentCounts.getOrDefault(a.getId(), 0)));
                    }
                }
            }
            card.put("artworksCount", totalWorks);
            card.put("totalLikes", totalLikes);
            card.put("sampleArtworks", samples);
            result.add(card);
        }
        return result;
    }

    public synchronized Map<String, Object> getArtistProfile(String artistId, String currentUserId) {
        User artist = getUserById(artistId);
        if (artist == null) throw new IllegalArgumentException("Художник не найден");

        Map<String, Object> profile = artist.toPublicMap();
        List<Map<String, Object>> works = queryArtworks("", "all", artistId, false, false, "newest", currentUserId);
        List<Map<String, Object>> reviews = db.query("""
                SELECT o.order_number AS orderNumber, o.title AS orderTitle,
                       o.review_rating AS rating, o.review_comment AS comment,
                       o.completed_at AS completedAt,
                       u.name AS clientName, u.avatar_color AS clientAvatarColor
                FROM orders o
                JOIN users u ON u.id = o.client_id
                WHERE o.artist_id = ? AND o.review_rating > 0
                ORDER BY o.completed_at DESC
                """, artistId);

        profile.put("artworks", works);
        profile.put("reviews", reviews);
        return profile;
    }

    // ==================== СООБЩЕНИЯ И ЧАТ (SQL) ====================

    public synchronized List<Map<String, Object>> getConversationsForUser(String userId) {
        List<Map<String, Object>> msgRows = db.query("""
                SELECT * FROM messages
                WHERE sender_id = ? OR recipient_id = ?
                ORDER BY created_at ASC
                """, userId, userId);

        Map<String, List<Message>> grouped = new LinkedHashMap<>();
        for (Map<String, Object> r : msgRows) {
            Message m = messageFromSqlRow(r);
            String otherId = userId.equals(m.getSenderId()) ? m.getRecipientId() : m.getSenderId();
            grouped.computeIfAbsent(otherId, k -> new ArrayList<>()).add(m);
        }

        Map<String, User> usersMap = loadAllUsersMapFromSql();
        List<Map<String, Object>> convList = new ArrayList<>();
        for (Map.Entry<String, List<Message>> e : grouped.entrySet()) {
            User other = usersMap.get(e.getKey());
            if (other == null) continue;
            List<Message> thread = e.getValue();
            Message last = thread.get(thread.size() - 1);
            int unread = 0;
            for (Message m : thread) {
                if (userId.equals(m.getRecipientId()) && !m.isRead()) unread++;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("partner", other.toPublicMap());
            item.put("lastMessage", last.toMap());
            item.put("unreadCount", unread);
            item.put("updatedAt", last.getCreatedAt());
            convList.add(item);
        }
        convList.sort((a, b) -> Long.compare(JsonCodec.getLong(b, "updatedAt", 0L), JsonCodec.getLong(a, "updatedAt", 0L)));
        return convList;
    }

    public synchronized Map<String, Object> getConversationThread(String currentUserId, String partnerId) {
        User partner = getUserById(partnerId);
        if (partner == null) throw new IllegalArgumentException("Собеседник не найден");

        String key = Message.buildConversationKey(currentUserId, partnerId);
        db.execute("UPDATE messages SET is_read = 1 WHERE conversation_key = ? AND recipient_id = ? AND is_read = 0",
                key, currentUserId);

        List<Map<String, Object>> rows = db.query(
                "SELECT * FROM messages WHERE conversation_key = ? ORDER BY created_at ASC", key);

        List<Map<String, Object>> thread = new ArrayList<>(rows.size());
        for (Map<String, Object> r : rows) {
            Message m = messageFromSqlRow(r);
            Map<String, Object> mm = m.toMap();
            if (!m.getRelatedArtworkId().isEmpty()) {
                Map<String, Object> artRow = db.queryOne(
                        "SELECT id, title, image_url AS imageUrl, price FROM artworks WHERE id = ?", m.getRelatedArtworkId());
                if (artRow != null) mm.put("relatedArtwork", artRow);
            }
            if (!m.getRelatedOrderId().isEmpty()) {
                Order ord = orderFromSqlRow(db.queryOne("SELECT * FROM orders WHERE id = ?", m.getRelatedOrderId()));
                if (ord != null) mm.put("relatedOrder", ord.toStorageMap());
            }
            thread.add(mm);
        }

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("partner", partner.toPublicMap());
        res.put("messages", thread);
        return res;
    }

    public synchronized Map<String, Object> sendMessage(String senderId, Map<String, Object> body) {
        String recipientId = JsonCodec.getString(body, "recipientId", "").trim();
        String text = JsonCodec.getString(body, "text", "").trim();
        String attachmentUrl = JsonCodec.getString(body, "attachmentUrl", "").trim();
        String relatedArtworkId = JsonCodec.getString(body, "relatedArtworkId", "").trim();
        String relatedOrderId = JsonCodec.getString(body, "relatedOrderId", "").trim();

        if (recipientId.isEmpty() || getUserById(recipientId) == null) {
            throw new IllegalArgumentException("Получатель сообщения не найден");
        }
        if (senderId.equals(recipientId)) {
            throw new IllegalArgumentException("Нельзя отправить сообщение самому себе");
        }
        if (text.isEmpty() && attachmentUrl.isEmpty()) {
            throw new IllegalArgumentException("Введите текст сообщения или прикрепите изображение");
        }

        String mid = "m-" + UUID.randomUUID().toString().substring(0, 8);
        long now = System.currentTimeMillis();
        insertMsgSql(mid, senderId, recipientId, text, attachmentUrl, relatedArtworkId, relatedOrderId, false, now);

        return messageFromSqlRow(db.queryOne("SELECT * FROM messages WHERE id = ?", mid)).toMap();
    }

    public synchronized int getUnreadCount(String userId) {
        if (userId == null || userId.isBlank()) return 0;
        Map<String, Object> r = db.queryOne(
                "SELECT COUNT(*) AS cnt FROM messages WHERE recipient_id = ? AND is_read = 0", userId);
        return r != null ? JsonCodec.getInt(r, "cnt", 0) : 0;
    }

    private Message messageFromSqlRow(Map<String, Object> r) {
        Message m = new Message();
        m.setId(JsonCodec.getString(r, "id", ""));
        m.setConversationKey(JsonCodec.getString(r, "conversation_key", ""));
        m.setSenderId(JsonCodec.getString(r, "sender_id", ""));
        m.setRecipientId(JsonCodec.getString(r, "recipient_id", ""));
        m.setText(JsonCodec.getString(r, "text", ""));
        m.setAttachmentUrl(JsonCodec.getString(r, "attachment_url", ""));
        m.setRelatedArtworkId(JsonCodec.getString(r, "related_artwork_id", ""));
        m.setRelatedOrderId(JsonCodec.getString(r, "related_order_id", ""));
        m.setRead(JsonCodec.getInt(r, "is_read", 0) != 0);
        m.setCreatedAt(JsonCodec.getLong(r, "created_at", 0L));
        return m;
    }

    // ==================== ЗАКАЗЫ И БЕЗОПАСНАЯ СДЕЛКА (SQL) ====================

    public synchronized List<Map<String, Object>> listOrdersForUser(String userId) {
        List<Map<String, Object>> rows = db.query("""
                SELECT * FROM orders
                WHERE client_id = ? OR artist_id = ?
                ORDER BY created_at DESC
                """, userId, userId);

        Map<String, User> usersMap = loadAllUsersMapFromSql();
        List<Map<String, Object>> res = new ArrayList<>(rows.size());
        for (Map<String, Object> r : rows) {
            Order o = orderFromSqlRow(r);
            res.add(enrichOrderMap(o, usersMap));
        }
        return res;
    }

    public synchronized Map<String, Object> getOrderDetail(String orderId, String userId) {
        Order o = orderFromSqlRow(db.queryOne("SELECT * FROM orders WHERE id = ?", orderId));
        if (o == null) throw new IllegalArgumentException("Заказ не найден");
        if (!userId.equals(o.getClientId()) && !userId.equals(o.getArtistId())) {
            throw new IllegalArgumentException("Нет доступа к этому заказу");
        }
        return enrichOrderMap(o, loadAllUsersMapFromSql());
    }

    private Map<String, Object> enrichOrderMap(Order o, Map<String, User> usersMap) {
        Artwork art = null;
        if (o.getArtworkId() != null && !o.getArtworkId().isEmpty()) {
            Map<String, Object> ar = db.queryOne("SELECT * FROM artworks WHERE id = ?", o.getArtworkId());
            if (ar != null) art = artworkFromSqlRow(ar, List.of());
        }
        Map<String, Object> om = o.toApiMap(usersMap.get(o.getClientId()), usersMap.get(o.getArtistId()), art);
        PaymentReceipt receipt = receiptFromSqlRow(db.queryOne("SELECT * FROM payment_receipts WHERE order_id = ?", o.getId()));
        if (receipt != null) {
            om.put("receipt", receipt.toMap());
        }
        return om;
    }

    public synchronized Map<String, Object> createOrder(String currentUserId, Map<String, Object> body) {
        Order created = db.inTransaction(() -> {
            String type = JsonCodec.getString(body, "type", "CUSTOM_COMMISSION").trim();
            String artworkId = JsonCodec.getString(body, "artworkId", "").trim();
            String artistId = JsonCodec.getString(body, "artistId", "").trim();
            String clientId = JsonCodec.getString(body, "clientId", "").trim();

            Order o = new Order();
            int seq = nextOrderSequence();
            o.setId("ord-" + seq);
            o.setOrderNumber("AS-" + seq);

            if ("ARTWORK_PURCHASE".equalsIgnoreCase(type)) {
                Map<String, Object> artRow = db.queryOne("SELECT * FROM artworks WHERE id = ?", artworkId);
                if (artRow == null) throw new IllegalArgumentException("Рисунок не найден");
                Artwork art = artworkFromSqlRow(artRow, List.of());
                if (!art.isForSale() || art.isSold()) {
                    throw new IllegalArgumentException("Эта работа недоступна для прямой покупки, но вы можете заказать похожий рисунок");
                }
                if (art.getArtistId().equals(currentUserId)) {
                    throw new IllegalArgumentException("Вы являетесь автором этой работы");
                }
                long price = art.getPrice();
                long fee = Math.round(price * 0.05);
                o.setType("ARTWORK_PURCHASE");
                o.setArtworkId(art.getId());
                o.setClientId(currentUserId);
                o.setArtistId(art.getArtistId());
                o.setTitle("Покупка готовой работы «" + art.getTitle() + "»");
                o.setDescription(JsonCodec.getString(body, "description",
                        "Приобретение авторской работы («" + art.getTechnique() + "», " + art.getDimensions() + ")."));
                o.setDeadlineDays(3);
                o.setReferenceImageUrl(art.getImageUrl());
                o.setPrice(price);
                o.setEscrowFee(fee);
                o.setTotalAmount(price + fee);
            } else {
                String resolvedClientId;
                String resolvedArtistId;
                if (!clientId.isEmpty() && !artistId.isEmpty()) {
                    resolvedClientId = clientId;
                    resolvedArtistId = artistId;
                } else if (!artistId.isEmpty() && !artistId.equals(currentUserId)) {
                    resolvedClientId = currentUserId;
                    resolvedArtistId = artistId;
                } else if (!clientId.isEmpty() && !clientId.equals(currentUserId)) {
                    resolvedClientId = clientId;
                    resolvedArtistId = currentUserId;
                } else {
                    throw new IllegalArgumentException("Не удалось определить участников заказа");
                }

                User artist = getUserById(resolvedArtistId);
                User client = getUserById(resolvedClientId);
                if (artist == null || client == null) {
                    throw new IllegalArgumentException("Участник заказа не найден");
                }

                String title = JsonCodec.getString(body, "title", "").trim();
                String desc = JsonCodec.getString(body, "description", "").trim();
                long price = JsonCodec.getLong(body, "price", Math.max(1000L, artist.getMinCommissionPrice()));
                int deadlineDays = Math.max(1, JsonCodec.getInt(body, "deadlineDays", 7));
                if (title.length() < 3) throw new IllegalArgumentException("Укажите название заказа (минимум 3 символа)");
                if (price < 300) throw new IllegalArgumentException("Минимальная сумма заказа — 300 ₽");

                long fee = Math.round(price * 0.05);
                o.setType("CUSTOM_COMMISSION");
                o.setArtworkId(artworkId);
                o.setClientId(resolvedClientId);
                o.setArtistId(resolvedArtistId);
                o.setTitle(title);
                o.setDescription(desc);
                o.setDeadlineDays(deadlineDays);
                o.setReferenceImageUrl(JsonCodec.getString(body, "referenceImageUrl", "").trim());
                o.setPrice(price);
                o.setEscrowFee(fee);
                o.setTotalAmount(price + fee);
            }

            o.setStatus("AWAITING_PAYMENT");
            o.setCreatedAt(System.currentTimeMillis());
            insertOrderSql(o);

            String recipientId = currentUserId.equals(o.getClientId()) ? o.getArtistId() : o.getClientId();
            insertMsgSql("m-" + UUID.randomUUID().toString().substring(0, 8),
                    currentUserId, recipientId,
                    "Создан заказ #" + o.getOrderNumber() + ": «" + o.getTitle() + "» на сумму " + o.getPrice() + " ₽.",
                    o.getReferenceImageUrl(), o.getArtworkId(), o.getId(), false, System.currentTimeMillis());

            return o;
        });

        return enrichOrderMap(created, loadAllUsersMapFromSql());
    }

    public synchronized Map<String, Object> payOrder(String orderId, String payerUserId, Map<String, Object> body) {
        Order updated = db.inTransaction(() -> {
            Order o = orderFromSqlRow(db.queryOne("SELECT * FROM orders WHERE id = ?", orderId));
            if (o == null) throw new IllegalArgumentException("Заказ не найден");
            if (!payerUserId.equals(o.getClientId())) {
                throw new IllegalArgumentException("Оплатить заказ может только заказчик этого заказа");
            }
            if (!"AWAITING_PAYMENT".equals(o.getStatus())) {
                throw new IllegalArgumentException("Этот заказ уже оплачен или завершён");
            }

            User payer = getUserById(payerUserId);
            User artist = getUserById(o.getArtistId());
            String method = JsonCodec.getString(body, "method", "CARD").trim().toUpperCase(Locale.ROOT);

            String cardBrand;
            String maskedAccount;

            switch (method) {
                case "CARD" -> {
                    PaymentValidator.ValidationResult vr = PaymentValidator.validateCard(
                            JsonCodec.getString(body, "cardNumber", ""),
                            JsonCodec.getString(body, "expiry", ""),
                            JsonCodec.getString(body, "cvv", ""),
                            JsonCodec.getString(body, "cardHolder", payer.getName())
                    );
                    if (!vr.valid()) throw new IllegalArgumentException(vr.errorMessage());
                    cardBrand = vr.cardBrand();
                    maskedAccount = vr.maskedCard();
                }
                case "SBP" -> {
                    cardBrand = "СБП";
                    maskedAccount = "СБП QR • " + JsonCodec.getString(body, "bankName", "СберБанк / Т-Банк");
                }
                case "WALLET" -> {
                    if (payer.getWalletBalance() < o.getTotalAmount()) {
                        throw new IllegalArgumentException("Недостаточно средств в кошельке ArtСфера (доступно "
                                + payer.getWalletBalance() + " ₽, требуется " + o.getTotalAmount() + " ₽)");
                    }
                    db.execute("UPDATE users SET wallet_balance = wallet_balance - ? WHERE id = ?", o.getTotalAmount(), payerUserId);
                    insertWalletTxSql(payerUserId, "ESCROW_PAYMENT", -o.getTotalAmount(),
                            "Оплата в Эскроу по заказу #" + o.getOrderNumber());
                    cardBrand = "Кошелёк ArtСфера";
                    maskedAccount = "Баланс @" + payer.getUsername();
                }
                default -> throw new IllegalArgumentException("Неизвестный способ оплаты: " + method);
            }

            long now = System.currentTimeMillis();
            String receiptNum = "CHK-2026-" + (1000 + (int) (Math.random() * 8999));

            if ("ARTWORK_PURCHASE".equals(o.getType()) && !o.getArtworkId().isEmpty()) {
                Map<String, Object> artRow = db.queryOne("SELECT image_url FROM artworks WHERE id = ?", o.getArtworkId());
                if (artRow != null) {
                    db.execute("UPDATE artworks SET sold = 1 WHERE id = ?", o.getArtworkId());
                    o.setDeliveredImageUrl(JsonCodec.getString(artRow, "image_url", ""));
                    o.setDeliveryNote("Цифровой оригинал высокого разрешения и сертификат подлинности готовы к получению.");
                    o.setStatus("DELIVERED");
                } else {
                    o.setStatus("ESCROW_PAID");
                }
            } else {
                o.setStatus("ESCROW_PAID");
            }

            o.setPaymentMethod(method);
            o.setReceiptNumber(receiptNum);
            o.setPaidAt(now);

            db.execute("""
                    UPDATE orders
                    SET status = ?, payment_method = ?, receipt_number = ?, paid_at = ?,
                        delivered_image_url = ?, delivery_note = ?
                    WHERE id = ?
                    """,
                    o.getStatus(), o.getPaymentMethod(), o.getReceiptNumber(), o.getPaidAt(),
                    o.getDeliveredImageUrl(), o.getDeliveryNote(), o.getId());

            PaymentReceipt receipt = new PaymentReceipt();
            receipt.setId("rcp-" + UUID.randomUUID().toString().substring(0, 8));
            receipt.setReceiptNumber(receiptNum);
            receipt.setOrderId(o.getId());
            receipt.setOrderNumber(o.getOrderNumber());
            receipt.setOrderTitle(o.getTitle());
            receipt.setPayerId(payer.getId());
            receipt.setPayerName(payer.getName());
            receipt.setArtistId(artist != null ? artist.getId() : o.getArtistId());
            receipt.setArtistName(artist != null ? artist.getName() : "Художник");
            receipt.setItemPrice(o.getPrice());
            receipt.setEscrowFee(o.getEscrowFee());
            receipt.setTotalPaid(o.getTotalAmount());
            receipt.setPaymentMethod(method);
            receipt.setCardBrand(cardBrand);
            receipt.setMaskedAccount(maskedAccount);
            receipt.setEscrowStatus("HELD_IN_ESCROW");
            receipt.setCreatedAt(now);
            insertReceiptSql(receipt);

            insertMsgSql("m-" + UUID.randomUUID().toString().substring(0, 8),
                    payerUserId, o.getArtistId(),
                    "Заказ #" + o.getOrderNumber() + " оплачен (" + o.getTotalAmount()
                            + " ₽ зарезервировано в Эскроу, чек " + receiptNum + "). Можно приступать к работе!",
                    "", "", o.getId(), false, now);

            return o;
        });

        return enrichOrderMap(updated, loadAllUsersMapFromSql());
    }

    public synchronized Map<String, Object> updateOrderStatus(String orderId, String actorId, Map<String, Object> body) {
        Order updated = db.inTransaction(() -> {
            Order o = orderFromSqlRow(db.queryOne("SELECT * FROM orders WHERE id = ?", orderId));
            if (o == null) throw new IllegalArgumentException("Заказ не найден");
            String action = JsonCodec.getString(body, "action", "").trim().toUpperCase(Locale.ROOT);
            long now = System.currentTimeMillis();

            switch (action) {
                case "START_WORK" -> {
                    if (!actorId.equals(o.getArtistId())) throw new IllegalArgumentException("Только художник может принять заказ в работу");
                    if (!"ESCROW_PAID".equals(o.getStatus())) throw new IllegalArgumentException("Заказ должен быть предварительно оплачен");
                    o.setStatus("IN_PROGRESS");
                    db.execute("UPDATE orders SET status = 'IN_PROGRESS' WHERE id = ?", o.getId());
                    insertMsgSql("m-" + UUID.randomUUID().toString().substring(0, 8),
                            actorId, o.getClientId(),
                            "Художник принял заказ #" + o.getOrderNumber() + " в работу!",
                            "", "", o.getId(), false, now);
                }
                case "DELIVER" -> {
                    if (!actorId.equals(o.getArtistId())) throw new IllegalArgumentException("Только художник может сдать готовую работу");
                    if (!"ESCROW_PAID".equals(o.getStatus()) && !"IN_PROGRESS".equals(o.getStatus()) && !"DELIVERED".equals(o.getStatus())) {
                        throw new IllegalArgumentException("Нельзя сдать неоплаченный или закрытый заказ");
                    }
                    String deliveredImg = JsonCodec.getString(body, "deliveredImageUrl", "").trim();
                    String note = JsonCodec.getString(body, "deliveryNote", "Готовая работа загружена на проверку!").trim();
                    if (deliveredImg.isEmpty() && o.getDeliveredImageUrl().isEmpty()) {
                        throw new IllegalArgumentException("Прикрепите изображение готового рисунка");
                    }
                    if (!deliveredImg.isEmpty()) o.setDeliveredImageUrl(deliveredImg);
                    o.setDeliveryNote(note);
                    o.setStatus("DELIVERED");
                    db.execute("UPDATE orders SET status = 'DELIVERED', delivered_image_url = ?, delivery_note = ? WHERE id = ?",
                            o.getDeliveredImageUrl(), o.getDeliveryNote(), o.getId());
                    insertMsgSql("m-" + UUID.randomUUID().toString().substring(0, 8),
                            actorId, o.getClientId(),
                            "Готовая работа по заказу #" + o.getOrderNumber() + " загружена на проверку! " + note,
                            o.getDeliveredImageUrl(), "", o.getId(), false, now);
                }
                case "APPROVE_AND_COMPLETE" -> {
                    if (!actorId.equals(o.getClientId())) throw new IllegalArgumentException("Подтвердить выполнение может только заказчик");
                    if (!"DELIVERED".equals(o.getStatus()) && !"IN_PROGRESS".equals(o.getStatus()) && !"ESCROW_PAID".equals(o.getStatus())) {
                        throw new IllegalArgumentException("Заказ не находится на этапе приёмки");
                    }
                    int rating = Math.min(5, Math.max(1, JsonCodec.getInt(body, "rating", 5)));
                    String reviewComment = JsonCodec.getString(body, "reviewComment", "Отличная работа, большое спасибо!").trim();

                    o.setStatus("COMPLETED");
                    o.setCompletedAt(now);
                    o.setReviewRating(rating);
                    o.setReviewComment(reviewComment);

                    db.execute("""
                            UPDATE orders
                            SET status = 'COMPLETED', completed_at = ?, review_rating = ?, review_comment = ?
                            WHERE id = ?
                            """, now, rating, reviewComment, o.getId());

                    User artist = getUserById(o.getArtistId());
                    if (artist != null) {
                        int prevCount = artist.getReviewsCount();
                        double newRating = (artist.getRating() * prevCount + rating) / (prevCount + 1.0);
                        db.execute("""
                                UPDATE users
                                SET wallet_balance = wallet_balance + ?, reviews_count = ?, rating = ?
                                WHERE id = ?
                                """, o.getPrice(), prevCount + 1, newRating, artist.getId());
                        insertWalletTxSql(artist.getId(), "ESCROW_RELEASE", o.getPrice(),
                                "Выплата из Эскроу за выполненный заказ #" + o.getOrderNumber());
                    }

                    db.execute("UPDATE payment_receipts SET escrow_status = 'RELEASED_TO_ARTIST' WHERE order_id = ?", o.getId());
                    insertMsgSql("m-" + UUID.randomUUID().toString().substring(0, 8),
                            actorId, o.getArtistId(),
                            "Заказ #" + o.getOrderNumber() + " принят с оценкой " + rating + "★! "
                                    + o.getPrice() + " ₽ переведены из Эскроу на баланс художника.",
                            "", "", o.getId(), false, now);
                }
                case "CANCEL" -> {
                    if (!actorId.equals(o.getClientId()) && !actorId.equals(o.getArtistId())) {
                        throw new IllegalArgumentException("Нет прав на отмену заказа");
                    }
                    if ("COMPLETED".equals(o.getStatus()) || "CANCELLED".equals(o.getStatus())) {
                        throw new IllegalArgumentException("Заказ уже завершён или отменён");
                    }
                    boolean wasPaid = !"AWAITING_PAYMENT".equals(o.getStatus());
                    o.setStatus("CANCELLED");
                    db.execute("UPDATE orders SET status = 'CANCELLED' WHERE id = ?", o.getId());

                    if (wasPaid) {
                        db.execute("UPDATE users SET wallet_balance = wallet_balance + ? WHERE id = ?", o.getTotalAmount(), o.getClientId());
                        insertWalletTxSql(o.getClientId(), "ESCROW_REFUND", o.getTotalAmount(),
                                "Возврат средств из Эскроу по отменённому заказу #" + o.getOrderNumber());
                    }
                    if (!o.getArtworkId().isEmpty() && "ARTWORK_PURCHASE".equals(o.getType())) {
                        db.execute("UPDATE artworks SET sold = 0 WHERE id = ?", o.getArtworkId());
                    }
                    db.execute("UPDATE payment_receipts SET escrow_status = 'REFUNDED_TO_CLIENT' WHERE order_id = ?", o.getId());

                    String otherId = actorId.equals(o.getClientId()) ? o.getArtistId() : o.getClientId();
                    insertMsgSql("m-" + UUID.randomUUID().toString().substring(0, 8),
                            actorId, otherId,
                            "Заказ #" + o.getOrderNumber() + " отменён."
                                    + (wasPaid ? " Средства из Безопасной сделки возвращены на кошелёк." : ""),
                            "", "", o.getId(), false, now);
                }
                default -> throw new IllegalArgumentException("Неизвестное действие: " + action);
            }
            return o;
        });

        return enrichOrderMap(updated, loadAllUsersMapFromSql());
    }

    public synchronized Map<String, Object> getReceiptByOrderId(String orderId, String userId) {
        Order o = orderFromSqlRow(db.queryOne("SELECT * FROM orders WHERE id = ?", orderId));
        if (o == null) throw new IllegalArgumentException("Заказ не найден");
        if (!userId.equals(o.getClientId()) && !userId.equals(o.getArtistId())) {
            throw new IllegalArgumentException("Нет доступа к чеку этого заказа");
        }
        PaymentReceipt r = receiptFromSqlRow(db.queryOne("SELECT * FROM payment_receipts WHERE order_id = ?", orderId));
        if (r == null) throw new IllegalArgumentException("Чек по этому заказу ещё не сформирован");
        return r.toMap();
    }

    public synchronized Map<String, Object> getPlatformStats() {
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("artworksCount", queryCount("artworks", null));
        stats.put("artistsCount", queryCount("users", "role = 'ARTIST'"));
        stats.put("ordersCount", queryCount("orders", null));
        stats.put("usersCount", queryCount("users", null));
        return stats;
    }

    public synchronized Map<String, Object> getDatabaseStatus() {
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("engine", "SQLite " + db.getSqliteVersion());
        info.put("databaseFile", "data/artsfera.sqlite");
        Map<String, Object> tables = new LinkedHashMap<>();
        tables.put("users", queryCount("users", null));
        tables.put("sessions", queryCount("sessions", "revoked = 0"));
        tables.put("email_verifications", queryCount("email_verifications", null));
        tables.put("artworks", queryCount("artworks", null));
        tables.put("artwork_likes", queryCount("artwork_likes", null));
        tables.put("comments", queryCount("comments", null));
        tables.put("messages", queryCount("messages", null));
        tables.put("orders", queryCount("orders", null));
        tables.put("payment_receipts", queryCount("payment_receipts", null));
        tables.put("wallet_transactions", queryCount("wallet_transactions", null));
        info.put("tables", tables);
        return info;
    }

    private int queryCount(String table, String whereClause) {
        String sql = "SELECT COUNT(*) AS cnt FROM " + table + (whereClause != null ? " WHERE " + whereClause : "");
        Map<String, Object> r = db.queryOne(sql);
        return r != null ? JsonCodec.getInt(r, "cnt", 0) : 0;
    }
}
