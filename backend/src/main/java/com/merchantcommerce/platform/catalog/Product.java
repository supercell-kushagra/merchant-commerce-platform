package com.merchantcommerce.platform.catalog;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;

import org.springframework.data.domain.Persistable;

/**
 * A product and its CURRENT price in paise. Orders will keep their own price snapshot at checkout,
 * so changing a price here never changes an existing order (PRD).
 */
@Entity
@Table(name = "catalog_product")
class Product implements Persistable<UUID> {

    @Id
    private UUID id;

    @Column(name = "merchant_id", nullable = false)
    private UUID merchantId;

    @Column(nullable = false)
    private String name;

    @Column(nullable = false)
    private String description;

    @Column(name = "price_paise", nullable = false)
    private long pricePaise;

    @Column(nullable = false)
    private boolean listed;

    @Column(name = "image_key")
    private String imageKey;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Transient
    private boolean isNew;

    protected Product() {
        // for JPA
    }

    static Product create(UUID merchantId, String name, String description, long pricePaise, boolean listed,
                          String imageKey, Instant now) {
        Product product = new Product();
        product.id = UUID.randomUUID();
        product.merchantId = merchantId;
        product.name = name;
        product.description = description;
        product.pricePaise = pricePaise;
        product.listed = listed;
        product.imageKey = imageKey;
        product.createdAt = now;
        product.updatedAt = now;
        product.isNew = true;
        return product;
    }

    void update(String name, String description, long pricePaise, boolean listed, String imageKey, Instant now) {
        this.name = name;
        this.description = description;
        this.pricePaise = pricePaise;
        this.listed = listed;
        this.imageKey = imageKey;
        this.updatedAt = now;
    }

    @Override
    public UUID getId() {
        return id;
    }

    @Override
    public boolean isNew() {
        return isNew;
    }

    UUID getMerchantId() {
        return merchantId;
    }

    String getName() {
        return name;
    }

    String getDescription() {
        return description;
    }

    long getPricePaise() {
        return pricePaise;
    }

    boolean isListed() {
        return listed;
    }

    String getImageKey() {
        return imageKey;
    }

    Instant getCreatedAt() {
        return createdAt;
    }
}
