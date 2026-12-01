package com.artsfera;

import com.artsfera.algorithms.ArtworkSorter;
import com.artsfera.algorithms.PaymentValidator;
import com.artsfera.algorithms.RecommendationEngine;
import com.artsfera.algorithms.SearchEngine;
import com.artsfera.algorithms.SecurityCrypto;
import com.artsfera.model.Artwork;
import com.artsfera.model.User;
import com.artsfera.storage.DataStore;
import com.artsfera.storage.JsonCodec;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Модульные и интеграционные тесты алгоритмов, базы данных SQLite,
 * подтверждения почты по 6-значному коду, постоянных сессий и Безопасной сделки.
 */
public class AlgorithmsAndStoreTest {

    public static void main(String[] args) throws Exception {
        testJsonCodecCyrillic();
        testSecurityCrypto();
        testLuhnPaymentValidator();
        testMergeSort();
        testSearchTrieAndLevenshtein();
        testJaccardRecommendations();
        testEmailVerificationLoginAndPersistentSession();
        testFullMarketplaceAndEscrowFlow();
        System.out.println("ALL JAVA + SQLITE TESTS PASSED SUCCESSFULLY!");
    }

    private static void assertTrue(boolean condition, String msg) {
        if (!condition) {
            throw new AssertionError("Assertion failed: " + msg);
        }
    }

    private static void testJsonCodecCyrillic() {
        Map<String, Object> src = Map.of(
                "title", "Дух северного сияния",
                "price", 4900L,
                "forSale", true,
                "tags", List.of("фэнтези", "акварель")
        );
        String json = JsonCodec.stringifyPretty(src);
        Map<String, Object> parsed = JsonCodec.parseObject(json);
        assertTrue("Дух северного сияния".equals(parsed.get("title")), "Кириллица в JSON должна сохраняться");
        assertTrue(JsonCodec.getLong(parsed, "price", 0) == 4900L, "Число должно корректно читаться");
        assertTrue(JsonCodec.getBoolean(parsed, "forSale", false), "Boolean должен корректно читаться");
    }

    private static void testSecurityCrypto() {
        String salt = SecurityCrypto.generateSalt();
        String hash = SecurityCrypto.hashPassword("SecretPass123!", salt);
        assertTrue(SecurityCrypto.verifyPassword("SecretPass123!", salt, hash), "Верный пароль должен проходить проверку");
        assertTrue(!SecurityCrypto.verifyPassword("WrongPass", salt, hash), "Неверный пароль должен отклоняться");

        String token = SecurityCrypto.issueToken("u-test", "ARTIST");
        assertTrue("u-test".equals(SecurityCrypto.verifyTokenAndGetUserId(token)), "Токен HMAC должен верифицироваться");
        assertTrue(SecurityCrypto.verifyTokenAndGetUserId(token + "tamper") == null, "Подделанный токен должен отклоняться");
    }

    private static void testLuhnPaymentValidator() {
        assertTrue(PaymentValidator.checkLuhn("2202206184254402"), "Тестовая карта МИР должна проходить алгоритм Луна");
        assertTrue(!PaymentValidator.checkLuhn("2202206184254403"), "Искажённый номер карты не должен проходить Луна");

        PaymentValidator.ValidationResult vr = PaymentValidator.validateCard("2202 2061 8425 4402", "12/28", "742", "Иван Петров");
        assertTrue(vr.valid(), "Корректная карта МИР должна быть валидна");
        assertTrue("МИР".equals(vr.cardBrand()), "Должна определяться платёжная система МИР");
    }

    private static void testMergeSort() {
        List<Integer> unsorted = List.of(42, 7, 19, 7, 3, 100, 15);
        List<Integer> sorted = ArtworkSorter.mergeSort(unsorted, Comparator.naturalOrder());
        assertTrue(List.of(3, 7, 7, 15, 19, 42, 100).equals(sorted), "MergeSort должен корректно сортировать список");
    }

    private static void testSearchTrieAndLevenshtein() {
        assertTrue(SearchEngine.levenshteinDistance("акварель", "акворель", 2) == 1, "Опечатка в 1 букву = расстояние 1");

        Artwork a1 = new Artwork();
        a1.setId("a1");
        a1.setArtistId("u1");
        a1.setTitle("Акварельный маяк у моря");
        a1.setCategory("Акварель");
        a1.setTags(List.of("маяк", "море"));

        User u1 = new User();
        u1.setId("u1");
        u1.setName("Софья Лебедева");

        SearchEngine engine = new SearchEngine();
        engine.rebuildIndex(List.of(a1), Map.of("u1", u1));

        List<String> suggestions = engine.suggest("аква", 5);
        assertTrue(!suggestions.isEmpty(), "Trie должен выдавать автодополнение по префиксу");

        List<Artwork> found = engine.search("акворельный", List.of(a1), Map.of("u1", u1));
        assertTrue(found.size() == 1 && "a1".equals(found.get(0).getId()), "Поиск Левенштейна должен находить с опечаткой");
    }

    private static void testJaccardRecommendations() {
        double sim = RecommendationEngine.jaccardSimilarity(
                Set.of("фэнтези", "зима", "лес"),
                Set.of("фэнтези", "зима", "горы")
        );
        assertTrue(Math.abs(sim - 0.5) < 1e-6, "Сходство Жаккара 2/4 должно быть равно 0.5");
    }

    @SuppressWarnings("unchecked")
    private static void testEmailVerificationLoginAndPersistentSession() throws Exception {
        Path tempDir = Files.createTempDirectory("artsfera-verify-test-");
        DataStore store = new DataStore(tempDir);

        Map<String, Object> step1 = store.startRegistration(Map.of(
                "name", "Патимат Художник",
                "username", "patimat_studio",
                "email", "patimat.test@gmail.com",
                "password", "mySecret777",
                "role", "ARTIST",
                "city", "Махачкала"
        ));

        String verId = JsonCodec.getString(step1, "verificationId", "");
        Map<String, Object> preview = (Map<String, Object>) step1.get("mailPreview");
        String realCode = JsonCodec.getString(preview, "code", "");
        assertTrue(realCode.length() == 6, "Должен генерироваться 6-значный код подтверждения");

        // Неверный код должен отклоняться
        boolean rejectedWrong = false;
        try {
            store.verifyRegistrationCode(verId, "patimat.test@gmail.com", "000000".equals(realCode) ? "111111" : "000000");
        } catch (IllegalArgumentException expected) {
            rejectedWrong = true;
        }
        assertTrue(rejectedWrong, "Неверный код подтверждения должен отклоняться");

        // Верный код подтверждает почту и создаёт пользователя в SQLite
        User verified = store.verifyRegistrationCode(verId, "patimat.test@gmail.com", realCode);
        assertTrue(verified.isEmailVerified(), "Почта должна быть отмечена как подтверждённая");

        // Проверяем вход по Email, по Логину (@username) И по русскому Имени/Псевдониму в любом регистре!
        assertTrue(store.authenticate("patimat.test@gmail.com", "mySecret777").getId().equals(verified.getId()), "Вход по Email");
        assertTrue(store.authenticate("@patimat_studio", "mySecret777").getId().equals(verified.getId()), "Вход по @логину");
        assertTrue(store.authenticate("ПАТИМАТ ХУДОЖНИК", "mySecret777").getId().equals(verified.getId()), "Вход по имени/псевдониму");

        // Создаём сессию и проверяем, что она сохраняется в SQLite даже после перезапуска сервера!
        String sessionToken = store.createSession(verified);
        store.getDatabase().close();

        DataStore restartedStore = new DataStore(tempDir);
        User restoredUser = restartedStore.getUserBySessionToken(sessionToken);
        assertTrue(restoredUser != null && restoredUser.getId().equals(verified.getId()),
                "Сессия входа должна сохраняться в SQLite после перезапуска сервера");

        restartedStore.revokeSession(sessionToken);
        assertTrue(restartedStore.getUserBySessionToken(sessionToken) == null, "После выхода сессия должна отзываться");
        restartedStore.getDatabase().close();
    }

    private static void testFullMarketplaceAndEscrowFlow() throws Exception {
        Path tempDir = Files.createTempDirectory("artsfera-sql-test-");
        DataStore store = new DataStore(tempDir);
        assertTrue(Files.exists(tempDir.resolve("artsfera.sqlite")), "Файл базы данных artsfera.sqlite должен существовать");

        User newArtist = store.registerUser("Илья Репин", "ilya_art", "ilya@test.ru", "pass123",
                "ARTIST", "Живопись маслом", "Санкт-Петербург", "Пишу портреты", 4000L);
        User newClient = store.registerUser("Павел Третьяков", "pavel_col", "pavel@test.ru", "pass123",
                "CLIENT", "Коллекционер", "Москва", "", 0L);

        Map<String, Object> art = store.createArtwork(newArtist.getId(), Map.of(
                "title", "Вечерний этюд",
                "category", "Традиционная живопись",
                "imageUrl", "/images/artworks/mountain_oil_canvas.jpg",
                "forSale", true,
                "price", 5000L
        ));
        assertTrue("Вечерний этюд".equals(art.get("title")), "Работа должна сохраняться в SQLite");

        Map<String, Object> order = store.createOrder(newClient.getId(), Map.of(
                "type", "CUSTOM_COMMISSION",
                "artistId", newArtist.getId(),
                "title", "Портрет маслом",
                "description", "Поясной портрет на холсте",
                "price", 4000L,
                "deadlineDays", 10
        ));
        String orderId = String.valueOf(order.get("id"));
        assertTrue("AWAITING_PAYMENT".equals(order.get("status")), "Новый заказ должен ожидать оплаты");

        Map<String, Object> paid = store.payOrder(orderId, newClient.getId(), Map.of(
                "method", "CARD",
                "cardNumber", "2202 2061 8425 4402",
                "expiry", "12/28",
                "cvv", "742",
                "cardHolder", "Pavel Tretyakov"
        ));
        assertTrue("ESCROW_PAID".equals(paid.get("status")), "После оплаты заказ должен перейти в ESCROW_PAID");

        Map<String, Object> delivered = store.updateOrderStatus(orderId, newArtist.getId(), Map.of(
                "action", "DELIVER",
                "deliveredImageUrl", "/images/artworks/cyber_portrait.jpg",
                "deliveryNote", "Портрет готов!"
        ));
        assertTrue("DELIVERED".equals(delivered.get("status")), "После загрузки работы статус DELIVERED");

        long balanceBefore = store.getUserById(newArtist.getId()).getWalletBalance();
        Map<String, Object> completed = store.updateOrderStatus(orderId, newClient.getId(), Map.of(
                "action", "APPROVE_AND_COMPLETE",
                "rating", 5,
                "reviewComment", "Шедевр!"
        ));
        assertTrue("COMPLETED".equals(completed.get("status")), "После приёмки статус COMPLETED");
        long balanceAfter = store.getUserById(newArtist.getId()).getWalletBalance();
        assertTrue(balanceAfter == balanceBefore + 4000L, "Средства из Эскроу должны начисляться художнику");
        store.getDatabase().close();
    }
}
