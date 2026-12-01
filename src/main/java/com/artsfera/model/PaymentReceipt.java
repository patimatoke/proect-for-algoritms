package com.artsfera.model;

import com.artsfera.storage.JsonCodec;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Электронный кассовый чек / сертификат Безопасной сделки (Эскроу).
 */
public class PaymentReceipt {
    private String id;
    private String receiptNumber;
    private String orderId;
    private String orderNumber;
    private String orderTitle;
    private String payerId;
    private String payerName;
    private String artistId;
    private String artistName;
    private long itemPrice;
    private long escrowFee;
    private long totalPaid;
    private String paymentMethod; // "CARD" | "SBP" | "WALLET"
    private String cardBrand;
    private String maskedAccount;
    private String escrowStatus; // "HELD_IN_ESCROW" | "RELEASED_TO_ARTIST" | "REFUNDED_TO_CLIENT"
    private long createdAt;

    public PaymentReceipt() {
    }

    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("receiptNumber", receiptNumber);
        m.put("orderId", orderId);
        m.put("orderNumber", orderNumber);
        m.put("orderTitle", orderTitle);
        m.put("payerId", payerId);
        m.put("payerName", payerName);
        m.put("artistId", artistId);
        m.put("artistName", artistName);
        m.put("itemPrice", itemPrice);
        m.put("escrowFee", escrowFee);
        m.put("totalPaid", totalPaid);
        m.put("paymentMethod", paymentMethod);
        m.put("cardBrand", cardBrand != null ? cardBrand : "");
        m.put("maskedAccount", maskedAccount != null ? maskedAccount : "");
        m.put("escrowStatus", escrowStatus);
        m.put("createdAt", createdAt);
        return m;
    }

    public static PaymentReceipt fromMap(Map<String, Object> m) {
        PaymentReceipt r = new PaymentReceipt();
        r.id = JsonCodec.getString(m, "id", "");
        r.receiptNumber = JsonCodec.getString(m, "receiptNumber", "");
        r.orderId = JsonCodec.getString(m, "orderId", "");
        r.orderNumber = JsonCodec.getString(m, "orderNumber", "");
        r.orderTitle = JsonCodec.getString(m, "orderTitle", "");
        r.payerId = JsonCodec.getString(m, "payerId", "");
        r.payerName = JsonCodec.getString(m, "payerName", "");
        r.artistId = JsonCodec.getString(m, "artistId", "");
        r.artistName = JsonCodec.getString(m, "artistName", "");
        r.itemPrice = JsonCodec.getLong(m, "itemPrice", 0L);
        r.escrowFee = JsonCodec.getLong(m, "escrowFee", 0L);
        r.totalPaid = JsonCodec.getLong(m, "totalPaid", 0L);
        r.paymentMethod = JsonCodec.getString(m, "paymentMethod", "CARD");
        r.cardBrand = JsonCodec.getString(m, "cardBrand", "");
        r.maskedAccount = JsonCodec.getString(m, "maskedAccount", "");
        r.escrowStatus = JsonCodec.getString(m, "escrowStatus", "HELD_IN_ESCROW");
        r.createdAt = JsonCodec.getLong(m, "createdAt", System.currentTimeMillis());
        return r;
    }

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public String getReceiptNumber() { return receiptNumber; }
    public void setReceiptNumber(String receiptNumber) { this.receiptNumber = receiptNumber; }
    public String getOrderId() { return orderId; }
    public void setOrderId(String orderId) { this.orderId = orderId; }
    public String getOrderNumber() { return orderNumber; }
    public void setOrderNumber(String orderNumber) { this.orderNumber = orderNumber; }
    public String getOrderTitle() { return orderTitle; }
    public void setOrderTitle(String orderTitle) { this.orderTitle = orderTitle; }
    public String getPayerId() { return payerId; }
    public void setPayerId(String payerId) { this.payerId = payerId; }
    public String getPayerName() { return payerName; }
    public void setPayerName(String payerName) { this.payerName = payerName; }
    public String getArtistId() { return artistId; }
    public void setArtistId(String artistId) { this.artistId = artistId; }
    public String getArtistName() { return artistName; }
    public void setArtistName(String artistName) { this.artistName = artistName; }
    public long getItemPrice() { return itemPrice; }
    public void setItemPrice(long itemPrice) { this.itemPrice = itemPrice; }
    public long getEscrowFee() { return escrowFee; }
    public void setEscrowFee(long escrowFee) { this.escrowFee = escrowFee; }
    public long getTotalPaid() { return totalPaid; }
    public void setTotalPaid(long totalPaid) { this.totalPaid = totalPaid; }
    public String getPaymentMethod() { return paymentMethod; }
    public void setPaymentMethod(String paymentMethod) { this.paymentMethod = paymentMethod; }
    public String getCardBrand() { return cardBrand; }
    public void setCardBrand(String cardBrand) { this.cardBrand = cardBrand; }
    public String getMaskedAccount() { return maskedAccount; }
    public void setMaskedAccount(String maskedAccount) { this.maskedAccount = maskedAccount; }
    public String getEscrowStatus() { return escrowStatus; }
    public void setEscrowStatus(String escrowStatus) { this.escrowStatus = escrowStatus; }
    public long getCreatedAt() { return createdAt; }
    public void setCreatedAt(long createdAt) { this.createdAt = createdAt; }
}
