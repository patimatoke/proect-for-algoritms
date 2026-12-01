package com.artsfera.model;

import com.artsfera.storage.JsonCodec;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Комментарий пользователя к рисунку.
 */
public class Comment {
    private String id;
    private String artworkId;
    private String authorId;
    private String authorName;
    private String authorRole;
    private String authorAvatarColor;
    private String text;
    private long createdAt;

    public Comment() {
    }

    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("artworkId", artworkId);
        m.put("authorId", authorId);
        m.put("authorName", authorName);
        m.put("authorRole", authorRole != null ? authorRole : "CLIENT");
        m.put("authorAvatarColor", authorAvatarColor != null ? authorAvatarColor : "#1E293B");
        m.put("text", text);
        m.put("createdAt", createdAt);
        return m;
    }

    public static Comment fromMap(Map<String, Object> m) {
        Comment c = new Comment();
        c.id = JsonCodec.getString(m, "id", "");
        c.artworkId = JsonCodec.getString(m, "artworkId", "");
        c.authorId = JsonCodec.getString(m, "authorId", "");
        c.authorName = JsonCodec.getString(m, "authorName", "");
        c.authorRole = JsonCodec.getString(m, "authorRole", "CLIENT");
        c.authorAvatarColor = JsonCodec.getString(m, "authorAvatarColor", "#1E293B");
        c.text = JsonCodec.getString(m, "text", "");
        c.createdAt = JsonCodec.getLong(m, "createdAt", System.currentTimeMillis());
        return c;
    }

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public String getArtworkId() { return artworkId; }
    public void setArtworkId(String artworkId) { this.artworkId = artworkId; }
    public String getAuthorId() { return authorId; }
    public void setAuthorId(String authorId) { this.authorId = authorId; }
    public String getAuthorName() { return authorName; }
    public void setAuthorName(String authorName) { this.authorName = authorName; }
    public String getAuthorRole() { return authorRole; }
    public void setAuthorRole(String authorRole) { this.authorRole = authorRole; }
    public String getAuthorAvatarColor() { return authorAvatarColor; }
    public void setAuthorAvatarColor(String authorAvatarColor) { this.authorAvatarColor = authorAvatarColor; }
    public String getText() { return text; }
    public void setText(String text) { this.text = text; }
    public long getCreatedAt() { return createdAt; }
    public void setCreatedAt(long createdAt) { this.createdAt = createdAt; }
}
