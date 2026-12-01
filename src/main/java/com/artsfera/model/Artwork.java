package com.artsfera.model;

import com.artsfera.storage.JsonCodec;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Художественная работа (рисунок / картина / иллюстрация), опубликованная художником.
 */
public class Artwork {
    private String id;
    private String artistId;
    private String title;
    private String description;
    private String category;
    private String technique;
    private String dimensions;
    private String imageUrl;
    private List<String> tags = new ArrayList<>();
    private boolean forSale;
    private long price;
    private boolean sold;
    private List<String> likedByUserIds = new ArrayList<>();
    private int views;
    private long createdAt;

    public Artwork() {
    }

    public Map<String, Object> toStorageMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("artistId", artistId);
        m.put("title", title);
        m.put("description", description != null ? description : "");
        m.put("category", category != null ? category : "Цифровая живопись");
        m.put("technique", technique != null ? technique : "");
        m.put("dimensions", dimensions != null ? dimensions : "");
        m.put("imageUrl", imageUrl);
        m.put("tags", new ArrayList<>(tags));
        m.put("forSale", forSale);
        m.put("price", price);
        m.put("sold", sold);
        m.put("likedByUserIds", new ArrayList<>(likedByUserIds));
        m.put("views", views);
        m.put("createdAt", createdAt);
        return m;
    }

    public Map<String, Object> toApiMap(User artist, String currentUserId, int commentsCount) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("artistId", artistId);
        if (artist != null) {
            m.put("artist", artist.toPublicMap());
        }
        m.put("title", title);
        m.put("description", description != null ? description : "");
        m.put("category", category != null ? category : "Цифровая живопись");
        m.put("technique", technique != null ? technique : "");
        m.put("dimensions", dimensions != null ? dimensions : "");
        m.put("imageUrl", imageUrl);
        m.put("tags", new ArrayList<>(tags));
        m.put("forSale", forSale);
        m.put("price", price);
        m.put("sold", sold);
        m.put("likesCount", likedByUserIds.size());
        m.put("likedByMe", currentUserId != null && likedByUserIds.contains(currentUserId));
        m.put("views", views);
        m.put("commentsCount", commentsCount);
        m.put("createdAt", createdAt);
        return m;
    }

    public static Artwork fromMap(Map<String, Object> m) {
        Artwork a = new Artwork();
        a.id = JsonCodec.getString(m, "id", "");
        a.artistId = JsonCodec.getString(m, "artistId", "");
        a.title = JsonCodec.getString(m, "title", "");
        a.description = JsonCodec.getString(m, "description", "");
        a.category = JsonCodec.getString(m, "category", "Цифровая живопись");
        a.technique = JsonCodec.getString(m, "technique", "");
        a.dimensions = JsonCodec.getString(m, "dimensions", "");
        a.imageUrl = JsonCodec.getString(m, "imageUrl", "");
        a.tags = JsonCodec.getStringList(m, "tags");
        a.forSale = JsonCodec.getBoolean(m, "forSale", false);
        a.price = JsonCodec.getLong(m, "price", 0L);
        a.sold = JsonCodec.getBoolean(m, "sold", false);
        a.likedByUserIds = JsonCodec.getStringList(m, "likedByUserIds");
        a.views = JsonCodec.getInt(m, "views", 0);
        a.createdAt = JsonCodec.getLong(m, "createdAt", System.currentTimeMillis());
        return a;
    }

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public String getArtistId() { return artistId; }
    public void setArtistId(String artistId) { this.artistId = artistId; }
    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }
    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }
    public String getCategory() { return category; }
    public void setCategory(String category) { this.category = category; }
    public String getTechnique() { return technique; }
    public void setTechnique(String technique) { this.technique = technique; }
    public String getDimensions() { return dimensions; }
    public void setDimensions(String dimensions) { this.dimensions = dimensions; }
    public String getImageUrl() { return imageUrl; }
    public void setImageUrl(String imageUrl) { this.imageUrl = imageUrl; }
    public List<String> getTags() { return tags; }
    public void setTags(List<String> tags) { this.tags = tags != null ? tags : new ArrayList<>(); }
    public boolean isForSale() { return forSale; }
    public void setForSale(boolean forSale) { this.forSale = forSale; }
    public long getPrice() { return price; }
    public void setPrice(long price) { this.price = price; }
    public boolean isSold() { return sold; }
    public void setSold(boolean sold) { this.sold = sold; }
    public List<String> getLikedByUserIds() { return likedByUserIds; }
    public void setLikedByUserIds(List<String> likedByUserIds) { this.likedByUserIds = likedByUserIds != null ? likedByUserIds : new ArrayList<>(); }
    public int getViews() { return views; }
    public void setViews(int views) { this.views = views; }
    public long getCreatedAt() { return createdAt; }
    public void setCreatedAt(long createdAt) { this.createdAt = createdAt; }
}
