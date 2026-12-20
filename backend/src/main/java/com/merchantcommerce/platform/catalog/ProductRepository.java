package com.merchantcommerce.platform.catalog;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

interface ProductRepository extends JpaRepository<Product, UUID> {

    List<Product> findByMerchantIdOrderByCreatedAtDesc(UUID merchantId);

    /** Ownership is part of the query: another merchant's product is simply "not found". */
    Optional<Product> findByIdAndMerchantId(UUID id, UUID merchantId);

    @Query("""
            select p from Product p
            where p.listed = true and p.merchantId in :merchantIds
            order by p.createdAt desc, p.id
            """)
    Page<Product> browse(Collection<UUID> merchantIds, Pageable pageable);

    /** {@code pattern} is a LIKE pattern built by the service with % and _ in user input escaped. */
    @Query("""
            select p from Product p
            where p.listed = true and p.merchantId in :merchantIds
              and lower(p.name) like :pattern escape '\\'
            order by p.createdAt desc, p.id
            """)
    Page<Product> browseByName(Collection<UUID> merchantIds, String pattern, Pageable pageable);
}
