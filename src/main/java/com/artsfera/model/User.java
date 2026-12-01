package com.artsfera.model;

import com.artsfera.storage.JsonCodec;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Пользователь платформы ArtSfera (Художник или Заказчик/Коллекционер).
 */
public class User {
    private String id;
    private String name;
    private String username;
    private String email;
    private String passwordHash;
    private String passwordSalt;
    private boolean emailVerified = true;
    private String role; // "ARTIST" | "CLIENT"
    private String avatarColor;
    private String avatarUrl;
    private String bio;
    private String specialization;
    private String city;
    private long minCommissionPrice;
    private boolean acceptingCommissions;
    private long walletBalance;
    private double rating;
    private int reviewsCount;
    private long createdAt;

    public User() {
    }

    public Map<String, Object> toStorageMap() {
        Map<String, Object> m = toPublicMap();
        m.put("email", email);
        m.put("passwordHash", passwordHash);
        m.put("passwordSalt", passwordSalt);
        m.put("emailVerified", emailVerified);
        m.put("walletBalance", walletBalance);
        return m;
    }

    public Map<String, Object> toSelfMap() {
        Map<String, Object> m = toPublicMap();
        m.put("email", email);
        m.put("emailVerified", emailVerified);
        m.put("walletBalance", walletBalance);
        return m;
    }

    public Map<String, Object> toPublicMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("name", name);
        m.put("username", username);
        m.put("role", role);
        m.put("emailVerified", emailVerified);
        m.put("avatarColor", avatarColor);
        m.put("avatarUrl", avatarUrl != null ? avatarUrl : "");
        m.put("bio", bio != null ? bio : "");
        m.put("specialization", specialization != null ? specialization : "");
        m.put("city", city != null ? city : "");
        m.put("minCommissionPrice", minCommissionPrice);
        m.put("acceptingCommissions", acceptingCommissions);
        m.put("rating", Math.round(rating * 10.0) / 10.0);
        m.put("reviewsCount", reviewsCount);
        m.put("createdAt", createdAt);
        return m;
    }

    public static User fromMap(Map<String, Object> m) {
        User u = new User();
        u.id = JsonCodec.getString(m, "id", "");
        u.name = JsonCodec.getString(m, "name", "");
        u.username = JsonCodec.getString(m, "username", "");
        u.email = JsonCodec.getString(m, "email", "");
        u.passwordHash = JsonCodec.getString(m, "passwordHash", "");
        u.passwordSalt = JsonCodec.getString(m, "passwordSalt", "");
        u.emailVerified = JsonCodec.getBoolean(m, "emailVerified", true);
        u.role = JsonCodec.getString(m, "role", "CLIENT");
        u.avatarColor = JsonCodec.getString(m, "avatarColor", "#5B4BFF");
        u.avatarUrl = JsonCodec.getString(m, "avatarUrl", "");
        u.bio = JsonCodec.getString(m, "bio", "");
        u.specialization = JsonCodec.getString(m, "specialization", "");
        u.city = JsonCodec.getString(m, "city", "");
        u.minCommissionPrice = JsonCodec.getLong(m, "minCommissionPrice", 2500L);
        u.acceptingCommissions = JsonCodec.getBoolean(m, "acceptingCommissions", true);
        u.walletBalance = JsonCodec.getLong(m, "walletBalance", 0L);
        u.rating = JsonCodec.getDouble(m, "rating", 5.0);
        u.reviewsCount = JsonCodec.getInt(m, "reviewsCount", 0);
        u.createdAt = JsonCodec.getLong(m, "createdAt", System.currentTimeMillis());
        return u;
    }

    public static User fromSqlRow(Map<String, Object> row) {
        if (row == null) return null;
        User u = new User();
        u.id = JsonCodec.getString(row, "id", "");
        u.name = JsonCodec.getString(row, "name", "");
        u.username = JsonCodec.getString(row, "username", "");
        u.email = JsonCodec.getString(row, "email", "");
        u.passwordHash = JsonCodec.getString(row, "password_hash", "");
        u.passwordSalt = JsonCodec.getString(row, "password_salt", "");
        u.emailVerified = JsonCodec.getInt(row, "email_verified", 1) != 0;
        u.role = JsonCodec.getString(row, "role", "CLIENT");
        u.avatarColor = JsonCodec.getString(row, "avatar_color", "#5B4BFF");
        u.avatarUrl = JsonCodec.getString(row, "avatar_url", "");
        u.bio = JsonCodec.getString(row, "bio", "");
        u.specialization = JsonCodec.getString(row, "specialization", "");
        u.city = JsonCodec.getString(row, "city", "");
        u.minCommissionPrice = JsonCodec.getLong(row, "min_commission_price", 2500L);
        u.acceptingCommissions = JsonCodec.getInt(row, "accepting_commissions", 1) != 0;
        u.walletBalance = JsonCodec.getLong(row, "wallet_balance", 0L);
        u.rating = JsonCodec.getDouble(row, "rating", 5.0);
        u.reviewsCount = JsonCodec.getInt(row, "reviews_count", 0);
        u.createdAt = JsonCodec.getLong(row, "created_at", System.currentTimeMillis());
        return u;
    }

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getUsername() { return username; }
    public void setUsername(String username) { this.username = username; }
    public String getEmail() { return email; }
    public void setEmail(String email) { this.email = email; }
    public String getPasswordHash() { return passwordHash; }
    public void setPasswordHash(String passwordHash) { this.passwordHash = passwordHash; }
    public String getPasswordSalt() { return passwordSalt; }
    public void setPasswordSalt(String passwordSalt) { this.passwordSalt = passwordSalt; }
    public boolean isEmailVerified() { return emailVerified; }
    public void setEmailVerified(boolean emailVerified) { this.emailVerified = emailVerified; }
    public String getRole() { return role; }
    public void setRole(String role) { this.role = role; }
    public String getAvatarColor() { return avatarColor; }
    public void setAvatarColor(String avatarColor) { this.avatarColor = avatarColor; }
    public String getAvatarUrl() { return avatarUrl; }
    public void setAvatarUrl(String avatarUrl) { this.avatarUrl = avatarUrl; }
    public String getBio() { return bio; }
    public void setBio(String bio) { this.bio = bio; }
    public String getSpecialization() { return specialization; }
    public void setSpecialization(String specialization) { this.specialization = specialization; }
    public String getCity() { return city; }
    public void setCity(String city) { this.city = city; }
    public long getMinCommissionPrice() { return minCommissionPrice; }
    public void setMinCommissionPrice(long minCommissionPrice) { this.minCommissionPrice = minCommissionPrice; }
    public boolean isAcceptingCommissions() { return acceptingCommissions; }
    public void setAcceptingCommissions(boolean acceptingCommissions) { this.acceptingCommissions = acceptingCommissions; }
    public long getWalletBalance() { return walletBalance; }
    public void setWalletBalance(long walletBalance) { this.walletBalance = walletBalance; }
    public double getRating() { return rating; }
    public void setRating(double rating) { this.rating = rating; }
    public int getReviewsCount() { return reviewsCount; }
    public void setReviewsCount(int reviewsCount) { this.reviewsCount = reviewsCount; }
    public long getCreatedAt() { return createdAt; }
    public void setCreatedAt(long createdAt) { this.createdAt = createdAt; }
}
