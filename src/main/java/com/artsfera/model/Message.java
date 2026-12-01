package com.artsfera.model;

import com.artsfera.storage.JsonCodec;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Личное сообщение между пользователем и художником (поддерживает вложения и привязку к заказу/рисунку).
 */
public class Message {
    private String id;
    private String conversationKey;
    private String senderId;
    private String recipientId;
    private String text;
    private String attachmentUrl;
    private String relatedArtworkId;
    private String relatedOrderId;
    private boolean read;
    private long createdAt;

    public Message() {
    }

    public static String buildConversationKey(String userA, String userB) {
        return userA.compareTo(userB) <= 0 ? userA + "::" + userB : userB + "::" + userA;
    }

    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("conversationKey", conversationKey);
        m.put("senderId", senderId);
        m.put("recipientId", recipientId);
        m.put("text", text != null ? text : "");
        m.put("attachmentUrl", attachmentUrl != null ? attachmentUrl : "");
        m.put("relatedArtworkId", relatedArtworkId != null ? relatedArtworkId : "");
        m.put("relatedOrderId", relatedOrderId != null ? relatedOrderId : "");
        m.put("read", read);
        m.put("createdAt", createdAt);
        return m;
    }

    public static Message fromMap(Map<String, Object> m) {
        Message msg = new Message();
        msg.id = JsonCodec.getString(m, "id", "");
        msg.senderId = JsonCodec.getString(m, "senderId", "");
        msg.recipientId = JsonCodec.getString(m, "recipientId", "");
        msg.conversationKey = JsonCodec.getString(m, "conversationKey",
                buildConversationKey(msg.senderId, msg.recipientId));
        msg.text = JsonCodec.getString(m, "text", "");
        msg.attachmentUrl = JsonCodec.getString(m, "attachmentUrl", "");
        msg.relatedArtworkId = JsonCodec.getString(m, "relatedArtworkId", "");
        msg.relatedOrderId = JsonCodec.getString(m, "relatedOrderId", "");
        msg.read = JsonCodec.getBoolean(m, "read", false);
        msg.createdAt = JsonCodec.getLong(m, "createdAt", System.currentTimeMillis());
        return msg;
    }

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public String getConversationKey() { return conversationKey; }
    public void setConversationKey(String conversationKey) { this.conversationKey = conversationKey; }
    public String getSenderId() { return senderId; }
    public void setSenderId(String senderId) { this.senderId = senderId; }
    public String getRecipientId() { return recipientId; }
    public void setRecipientId(String recipientId) { this.recipientId = recipientId; }
    public String getText() { return text; }
    public void setText(String text) { this.text = text; }
    public String getAttachmentUrl() { return attachmentUrl; }
    public void setAttachmentUrl(String attachmentUrl) { this.attachmentUrl = attachmentUrl; }
    public String getRelatedArtworkId() { return relatedArtworkId; }
    public void setRelatedArtworkId(String relatedArtworkId) { this.relatedArtworkId = relatedArtworkId; }
    public String getRelatedOrderId() { return relatedOrderId; }
    public void setRelatedOrderId(String relatedOrderId) { this.relatedOrderId = relatedOrderId; }
    public boolean isRead() { return read; }
    public void setRead(boolean read) { this.read = read; }
    public long getCreatedAt() { return createdAt; }
    public void setCreatedAt(long createdAt) { this.createdAt = createdAt; }
}
