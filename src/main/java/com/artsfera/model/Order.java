package com.artsfera.model;

import com.artsfera.storage.JsonCodec;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Заказ (покупка готового рисунка или индивидуальный заказ / коммишен с безопасной сделкой эскроу).
 */
public class Order {
    private String id;
    private String orderNumber;
    private String type; // "CUSTOM_COMMISSION" | "ARTWORK_PURCHASE"
    private String artworkId;
    private String clientId;
    private String artistId;
    private String title;
    private String description;
    private int deadlineDays;
    private String referenceImageUrl;
    private String deliveredImageUrl;
    private String deliveryNote;
    private long price;
    private long escrowFee;
    private long totalAmount;
    /**
     * Статусы:
     * AWAITING_PAYMENT — Ожидает оплаты
     * ESCROW_PAID      — Оплачен (деньги зарезервированы в Безопасной сделке)
     * IN_PROGRESS      — Художник работает над рисунком
     * DELIVERED        — Готовая работа загружена художником на проверку
     * COMPLETED        — Заказ принят заказчиком, средства выплачены художнику
     * CANCELLED        — Отменён (средства возвращены заказчику)
     */
    private String status;
    private String paymentMethod;
    private String receiptNumber;
    private long paidAt;
    private long completedAt;
    private int reviewRating;
    private String reviewComment;
    private long createdAt;

    public Order() {
    }

    public Map<String, Object> toStorageMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("orderNumber", orderNumber);
        m.put("type", type);
        m.put("artworkId", artworkId != null ? artworkId : "");
        m.put("clientId", clientId);
        m.put("artistId", artistId);
        m.put("title", title);
        m.put("description", description != null ? description : "");
        m.put("deadlineDays", deadlineDays);
        m.put("referenceImageUrl", referenceImageUrl != null ? referenceImageUrl : "");
        m.put("deliveredImageUrl", deliveredImageUrl != null ? deliveredImageUrl : "");
        m.put("deliveryNote", deliveryNote != null ? deliveryNote : "");
        m.put("price", price);
        m.put("escrowFee", escrowFee);
        m.put("totalAmount", totalAmount);
        m.put("status", status);
        m.put("paymentMethod", paymentMethod != null ? paymentMethod : "");
        m.put("receiptNumber", receiptNumber != null ? receiptNumber : "");
        m.put("paidAt", paidAt);
        m.put("completedAt", completedAt);
        m.put("reviewRating", reviewRating);
        m.put("reviewComment", reviewComment != null ? reviewComment : "");
        m.put("createdAt", createdAt);
        return m;
    }

    public Map<String, Object> toApiMap(User client, User artist, Artwork artwork) {
        Map<String, Object> m = toStorageMap();
        if (client != null) m.put("client", client.toPublicMap());
        if (artist != null) m.put("artist", artist.toPublicMap());
        if (artwork != null) m.put("artwork", artwork.toApiMap(artist, null, 0));
        return m;
    }

    public static Order fromMap(Map<String, Object> m) {
        Order o = new Order();
        o.id = JsonCodec.getString(m, "id", "");
        o.orderNumber = JsonCodec.getString(m, "orderNumber", "");
        o.type = JsonCodec.getString(m, "type", "CUSTOM_COMMISSION");
        o.artworkId = JsonCodec.getString(m, "artworkId", "");
        o.clientId = JsonCodec.getString(m, "clientId", "");
        o.artistId = JsonCodec.getString(m, "artistId", "");
        o.title = JsonCodec.getString(m, "title", "");
        o.description = JsonCodec.getString(m, "description", "");
        o.deadlineDays = JsonCodec.getInt(m, "deadlineDays", 7);
        o.referenceImageUrl = JsonCodec.getString(m, "referenceImageUrl", "");
        o.deliveredImageUrl = JsonCodec.getString(m, "deliveredImageUrl", "");
        o.deliveryNote = JsonCodec.getString(m, "deliveryNote", "");
        o.price = JsonCodec.getLong(m, "price", 0L);
        o.escrowFee = JsonCodec.getLong(m, "escrowFee", 0L);
        o.totalAmount = JsonCodec.getLong(m, "totalAmount", o.price + o.escrowFee);
        o.status = JsonCodec.getString(m, "status", "AWAITING_PAYMENT");
        o.paymentMethod = JsonCodec.getString(m, "paymentMethod", "");
        o.receiptNumber = JsonCodec.getString(m, "receiptNumber", "");
        o.paidAt = JsonCodec.getLong(m, "paidAt", 0L);
        o.completedAt = JsonCodec.getLong(m, "completedAt", 0L);
        o.reviewRating = JsonCodec.getInt(m, "reviewRating", 0);
        o.reviewComment = JsonCodec.getString(m, "reviewComment", "");
        o.createdAt = JsonCodec.getLong(m, "createdAt", System.currentTimeMillis());
        return o;
    }

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public String getOrderNumber() { return orderNumber; }
    public void setOrderNumber(String orderNumber) { this.orderNumber = orderNumber; }
    public String getType() { return type; }
    public void setType(String type) { this.type = type; }
    public String getArtworkId() { return artworkId; }
    public void setArtworkId(String artworkId) { this.artworkId = artworkId; }
    public String getClientId() { return clientId; }
    public void setClientId(String clientId) { this.clientId = clientId; }
    public String getArtistId() { return artistId; }
    public void setArtistId(String artistId) { this.artistId = artistId; }
    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }
    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }
    public int getDeadlineDays() { return deadlineDays; }
    public void setDeadlineDays(int deadlineDays) { this.deadlineDays = deadlineDays; }
    public String getReferenceImageUrl() { return referenceImageUrl; }
    public void setReferenceImageUrl(String referenceImageUrl) { this.referenceImageUrl = referenceImageUrl; }
    public String getDeliveredImageUrl() { return deliveredImageUrl; }
    public void setDeliveredImageUrl(String deliveredImageUrl) { this.deliveredImageUrl = deliveredImageUrl; }
    public String getDeliveryNote() { return deliveryNote; }
    public void setDeliveryNote(String deliveryNote) { this.deliveryNote = deliveryNote; }
    public long getPrice() { return price; }
    public void setPrice(long price) { this.price = price; }
    public long getEscrowFee() { return escrowFee; }
    public void setEscrowFee(long escrowFee) { this.escrowFee = escrowFee; }
    public long getTotalAmount() { return totalAmount; }
    public void setTotalAmount(long totalAmount) { this.totalAmount = totalAmount; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public String getPaymentMethod() { return paymentMethod; }
    public void setPaymentMethod(String paymentMethod) { this.paymentMethod = paymentMethod; }
    public String getReceiptNumber() { return receiptNumber; }
    public void setReceiptNumber(String receiptNumber) { this.receiptNumber = receiptNumber; }
    public long getPaidAt() { return paidAt; }
    public void setPaidAt(long paidAt) { this.paidAt = paidAt; }
    public long getCompletedAt() { return completedAt; }
    public void setCompletedAt(long completedAt) { this.completedAt = completedAt; }
    public int getReviewRating() { return reviewRating; }
    public void setReviewRating(int reviewRating) { this.reviewRating = reviewRating; }
    public String getReviewComment() { return reviewComment; }
    public void setReviewComment(String reviewComment) { this.reviewComment = reviewComment; }
    public long getCreatedAt() { return createdAt; }
    public void setCreatedAt(long createdAt) { this.createdAt = createdAt; }
}
