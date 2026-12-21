package com.merchantcommerce.platform.merchant;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.merchantcommerce.platform.merchant.api.MerchantStatus;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

interface MerchantRepository extends JpaRepository<Merchant, UUID> {

    Optional<Merchant> findByOwnerUserId(UUID ownerUserId);

    /** SELECT … FOR UPDATE: concurrent status changes on one merchant run one after the other. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select m from Merchant m where m.id = :id")
    Optional<Merchant> findForUpdateById(UUID id);

    @Query("select m.id from Merchant m where m.status = :status")
    List<UUID> findIdsByStatus(MerchantStatus status);

    long countByStatus(MerchantStatus status);

    List<Merchant> findByIdIn(Collection<UUID> ids);

    List<Merchant> findAllByOrderByCreatedAtDesc();
}
