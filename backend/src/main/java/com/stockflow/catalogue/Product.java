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
@Table(name = "products")
class Product {
    @Id
    @UuidGenerator
    @Column(name = "id", nullable = false, updatable = false, columnDefinition = "BINARY(16)")
    private UUID id;

    @Column(name = "sku", nullable = false, length = 50, updatable = false)
    private String sku;

    @Column(name = "product_name", nullable = false, length = 200)
    private String name;

    @Column(name = "category_id", columnDefinition = "BINARY(16)")
    private UUID categoryId;

    @Column(name = "base_unit_code", length = 3)
    private String baseUnitCode;

    @Column(name = "description", length = 2000)
    private String description;

    @Column(name = "brand", length = 120)
    private String brand;

    @Column(name = "manufacturer", length = 120)
    private String manufacturer;

    @Column(name = "model_number", length = 120)
    private String modelNumber;

    @Enumerated(EnumType.STRING)
    @Column(name = "lifecycle_status", nullable = false, length = 16)
    private ProductStatus status;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;

    protected Product() { }

    static Product create(String sku, String name, UUID categoryId, String baseUnitCode, String description,
                          String brand, String manufacturer, String modelNumber) {
        Product product = new Product();
        product.sku = canonicalSku(sku);
        product.name = requiredText(name, 200, "Product name");
        product.categoryId = categoryId;
        product.baseUnitCode = baseUnitCode;
        product.description = optionalText(description, 2000, "Product description");
        product.brand = optionalText(brand, 120, "Brand");
        product.manufacturer = optionalText(manufacturer, 120, "Manufacturer");
        product.modelNumber = optionalText(modelNumber, 120, "Model number");
        product.status = ProductStatus.DRAFT;
        return product;
    }

    void update(String name, UUID categoryId, String baseUnitCode, String description, String brand,
                String manufacturer, String modelNumber) {
        this.name = requiredText(name, 200, "Product name");
        this.categoryId = categoryId;
        this.baseUnitCode = baseUnitCode;
        this.description = optionalText(description, 2000, "Product description");
        this.brand = optionalText(brand, 120, "Brand");
        this.manufacturer = optionalText(manufacturer, 120, "Manufacturer");
        this.modelNumber = optionalText(modelNumber, 120, "Model number");
    }

    void transitionTo(ProductStatus status) { this.status = status; }

    static String canonicalSku(String value) {
        if (value == null) throw new IllegalArgumentException("Product SKU is required.");
        String canonical = value.strip().toUpperCase(Locale.ROOT);
        if (!canonical.matches("[A-Z0-9_-]{1,50}")) {
            throw new IllegalArgumentException("Product SKU must contain 1 to 50 letters, digits, hyphens or underscores.");
        }
        return canonical;
    }

    private static String requiredText(String value, int maximum, String label) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(label + " is required.");
        String normalized = value.strip();
        if (normalized.length() > maximum) throw new IllegalArgumentException(label + " must not exceed " + maximum + " characters.");
        return normalized;
    }

    private static String optionalText(String value, int maximum, String label) {
        if (value == null || value.isBlank()) return null;
        return requiredText(value, maximum, label);
    }

    UUID id() { return id; }
    String sku() { return sku; }
    String name() { return name; }
    UUID categoryId() { return categoryId; }
    String baseUnitCode() { return baseUnitCode; }
    String description() { return description; }
    String brand() { return brand; }
    String manufacturer() { return manufacturer; }
    String modelNumber() { return modelNumber; }
    ProductStatus status() { return status; }
    Instant createdAt() { return createdAt; }
    Instant updatedAt() { return updatedAt; }
    Long version() { return version; }
}
