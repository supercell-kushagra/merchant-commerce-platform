package com.merchantcommerce.platform.merchant;

import java.time.Instant;
import java.util.UUID;

import com.merchantcommerce.platform.common.web.ConflictException;
import com.merchantcommerce.platform.merchant.api.MerchantStatus;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;

import org.springframework.data.domain.Persistable;

/**
 * A store. Status changes happen only through {@link #activate} and {@link #suspend}, which hold the
 * allowed transitions in one place:
 * <pre>
 *   PENDING ──activate──▶ ACTIVE ──suspend──▶ SUSPENDED
 *                           ▲                     │
 *                           └──────activate───────┘
 * </pre>
 */
@Entity
@Table(name = "merchant_merchant")
class Merchant implements Persistable<UUID> {

    @Id
    private UUID id;

    @Column(name = "owner_user_id", nullable = false)
    private UUID ownerUserId;

    @Column(nullable = false)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private MerchantStatus status;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Transient
    private boolean isNew;

    protected Merchant() {
        // for JPA
    }

    static Merchant apply(UUID ownerUserId, String name, Instant now) {
        Merchant merchant = new Merchant();
        merchant.id = UUID.randomUUID();
        merchant.ownerUserId = ownerUserId;
        merchant.name = name;
        merchant.status = MerchantStatus.PENDING;
        merchant.createdAt = now;
        merchant.updatedAt = now;
        merchant.isNew = true;
        return merchant;
    }

    /** @return true if the status changed; false if it was already ACTIVE (repeating is harmless). */
    boolean activate(Instant now) {
        if (status == MerchantStatus.ACTIVE) {
            return false;
        }
        status = MerchantStatus.ACTIVE;
        updatedAt = now;
        return true;
    }

    /** @return true if the status changed; false if it was already SUSPENDED. */
    boolean suspend(Instant now) {
        if (status == MerchantStatus.SUSPENDED) {
            return false;
        }
        if (status == MerchantStatus.PENDING) {
            throw new ConflictException("A pending merchant cannot be suspended; it is not active yet");
        }
        status = MerchantStatus.SUSPENDED;
        updatedAt = now;
        return true;
    }

    @Override
    public UUID getId() {
        return id;
    }

    @Override
    public boolean isNew() {
        return isNew;
    }

    UUID getOwnerUserId() {
        return ownerUserId;
    }

    String getName() {
        return name;
    }

    MerchantStatus getStatus() {
        return status;
    }

    Instant getCreatedAt() {
        return createdAt;
    }
}
