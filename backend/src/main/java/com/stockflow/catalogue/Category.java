package com.stockflow.catalogue;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;
import org.hibernate.annotations.UuidGenerator;

import java.time.Instant;
import java.util.Locale;
import java.util.UUID;

@Entity
@Table(name = "categories")
class Category {
    @Id
    @UuidGenerator
    @Column(name = "id", nullable = false, updatable = false, columnDefinition = "BINARY(16)")
    private UUID id;

    @Column(name = "category_code", nullable = false, length = 50, updatable = false)
    private String code;

    @Column(name = "name", nullable = false, length = 120)
    private String name;

    @Column(name = "description", length = 1000)
    private String description;

    @Column(name = "parent_id", columnDefinition = "BINARY(16)")
    private UUID parentId;

    @Enumerated(EnumType.STRING)
    @Column(name = "lifecycle_status", nullable = false, length = 16)
    private CategoryStatus status;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;

    protected Category() { }

    static Category create(String code, String name, String description, UUID parentId) {
        Category category = new Category();
        category.code = canonicalCode(code);
        category.name = displayName(name);
        category.description = description(description);
        category.parentId = parentId;
        category.status = CategoryStatus.ACTIVE;
        return category;
    }

    void update(String name, String description) {
        this.name = displayName(name);
        this.description = description(description);
    }

    void moveTo(UUID parentId) { this.parentId = parentId; }

    void transitionTo(CategoryStatus status) { this.status = status; }

    static String canonicalCode(String value) {
        if (value == null) throw new IllegalArgumentException("Category code is required.");
        String code = value.strip().toUpperCase(Locale.ROOT);
        if (!code.matches("[A-Z0-9_-]{1,50}")) {
            throw new IllegalArgumentException("Category code must contain 1 to 50 uppercase letters, digits, hyphens or underscores.");
        }
        return code;
    }

    static String displayName(String value) {
        if (value == null) throw new IllegalArgumentException("Category name is required.");
        String display = value.strip();
        if (display.isEmpty() || display.length() > 120) {
            throw new IllegalArgumentException("Category name must contain 1 to 120 characters.");
        }
        return display;
    }

    static String normalizedName(String value) { return displayName(value).toLowerCase(Locale.ROOT); }

    static String description(String value) {
        if (value != null && value.length() > 1000) throw new IllegalArgumentException("Category description must not exceed 1000 characters.");
        return value == null || value.isBlank() ? null : value.strip();
    }

    UUID id() { return id; }
    String code() { return code; }
    String name() { return name; }
    String description() { return description; }
    UUID parentId() { return parentId; }
    CategoryStatus status() { return status; }
    Instant createdAt() { return createdAt; }
    Instant updatedAt() { return updatedAt; }
    Long version() { return version; }
}
