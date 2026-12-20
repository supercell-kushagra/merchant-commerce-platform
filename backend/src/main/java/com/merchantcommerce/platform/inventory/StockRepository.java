package com.merchantcommerce.platform.inventory;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

interface StockRepository extends JpaRepository<Stock, UUID> {

    /**
     * SELECT … FOR UPDATE on the stock row. A second transaction changing the same product waits
     * here until the first commits, then reads the updated counters, so no update is lost.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from Stock s where s.productId = :productId")
    Optional<Stock> findForUpdate(UUID productId);

    List<Stock> findByProductIdIn(Collection<UUID> productIds);
}
