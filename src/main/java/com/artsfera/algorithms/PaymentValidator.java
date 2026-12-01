package com.artsfera.algorithms;

import java.time.YearMonth;

/**
 * Алгоритм Луна (Luhn Algorithm, O(n)) и валидация реквизитов банковских карт
 * для страницы безопасной оплаты (МИР, Visa, Mastercard, UnionPay).
 */
public final class PaymentValidator {

    public record ValidationResult(boolean valid, String errorMessage, String cardBrand, String maskedCard) {
    }

    private PaymentValidator() {
    }

    /**
     * Классический алгоритм Луна для проверки контрольной цифры номера банковской карты.
     * Временная сложность: O(n), пространственная сложность: O(1).
     */
    public static boolean checkLuhn(String digitsOnly) {
        if (digitsOnly == null || digitsOnly.length() < 13 || digitsOnly.length() > 19) {
            return false;
        }
        int sum = 0;
        boolean alternate = false;
        for (int i = digitsOnly.length() - 1; i >= 0; i--) {
            char c = digitsOnly.charAt(i);
            if (c < '0' || c > '9') return false;
            int n = c - '0';
            if (alternate) {
                n *= 2;
                if (n > 9) {
                    n -= 9;
                }
            }
            sum += n;
            alternate = !alternate;
        }
        return (sum % 10) == 0;
    }

    public static String detectCardBrand(String digits) {
        if (digits == null || digits.isEmpty()) return "Карта";
        if (digits.startsWith("2200") || digits.startsWith("2201") || digits.startsWith("2202")
                || digits.startsWith("2203") || digits.startsWith("2204")) {
            return "МИР";
        }
        if (digits.startsWith("4")) {
            return "Visa";
        }
        if (digits.length() >= 2) {
            int prefix2 = Integer.parseInt(digits.substring(0, 2));
            if (prefix2 >= 51 && prefix2 <= 55) return "Mastercard";
            if (prefix2 == 62) return "UnionPay";
        }
        if (digits.length() >= 4) {
            int prefix4 = Integer.parseInt(digits.substring(0, 4));
            if (prefix4 >= 2221 && prefix4 <= 2720) return "Mastercard";
        }
        return "Банковская карта";
    }

    public static String normalizeDigits(String raw) {
        if (raw == null) return "";
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c >= '0' && c <= '9') {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    public static ValidationResult validateCard(String cardNumber, String expiry, String cvv, String cardHolder) {
        String digits = normalizeDigits(cardNumber);
        if (digits.length() < 16 || digits.length() > 19) {
            return new ValidationResult(false, "Введите корректный 16-значный номер карты", "", "");
        }
        if (!checkLuhn(digits)) {
            return new ValidationResult(false, "Номер карты не прошёл проверку контрольной суммы (алгоритм Луна)", "", "");
        }
        if (expiry == null || !expiry.trim().matches("^(0[1-9]|1[0-2])\\s*/\\s*(\\d{2}|\\d{4})$")) {
            return new ValidationResult(false, "Укажите срок действия карты в формате ММ/ГГ", "", "");
        }
        String[] expParts = expiry.trim().split("/");
        int month = Integer.parseInt(expParts[0].trim());
        int year = Integer.parseInt(expParts[1].trim());
        if (year < 100) year += 2000;
        YearMonth cardYm = YearMonth.of(year, month);
        if (cardYm.isBefore(YearMonth.now())) {
            return new ValidationResult(false, "Срок действия указанной карты истёк", "", "");
        }
        String cvvDigits = normalizeDigits(cvv);
        if (cvvDigits.length() < 3 || cvvDigits.length() > 4) {
            return new ValidationResult(false, "Укажите 3-значный код безопасности CVV/CVC", "", "");
        }
        if (cardHolder == null || cardHolder.trim().length() < 2) {
            return new ValidationResult(false, "Укажите имя владельца карты", "", "");
        }
        String brand = detectCardBrand(digits);
        String last4 = digits.substring(digits.length() - 4);
        String masked = brand + " •••• " + last4;
        return new ValidationResult(true, null, brand, masked);
    }
}
