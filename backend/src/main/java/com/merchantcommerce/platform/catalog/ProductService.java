package com.merchantcommerce.platform.catalog;

import java.time.Clock;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import com.merchantcommerce.platform.catalog.api.ProductCatalog;
import com.merchantcommerce.platform.catalog.api.ProductSnapshot;
import com.merchantcommerce.platform.common.web.BadRequestException;
import com.merchantcommerce.platform.common.web.ForbiddenException;
import com.merchantcommerce.platform.common.web.NotFoundException;
import com.merchantcommerce.platform.identity.api.AuthenticatedUser;
import com.merchantcommerce.platform.identity.api.DemoAccounts;
import com.merchantcommerce.platform.inventory.api.StockLedger;
import com.merchantcommerce.platform.inventory.api.StockLevel;
import com.merchantcommerce.platform.merchant.api.MerchantDirectory;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

@Service
class ProductService implements ProductCatalog {

    private final ProductRepository products;
    private final StockLedger stockLedger;
    private final MerchantDirectory merchants;
    private final DemoAccounts demoAccounts;
    private final Clock clock;

    static final String DEMO_LOCKED =
            "The demo store's product names, descriptions and photos are locked; price, listing, stock and orders work";

    ProductService(ProductRepository products, StockLedger stockLedger, MerchantDirectory merchants,
                   DemoAccounts demoAccounts, Clock clock) {
        this.products = products;
        this.stockLedger = stockLedger;
        this.merchants = merchants;
        this.demoAccounts = demoAccounts;
        this.clock = clock;
    }

    private static void requireKnownImage(String imageKey) {
        if (!ProductImages.isAllowed(imageKey)) {
            throw new BadRequestException("Unknown product image");
        }
    }

    record ProductWithStock(Product product, StockLevel stock) {
    }

    record CustomerView(Product product, String merchantName, int available) {
    }

    record CustomerPage(List<CustomerView> items, int page, int size, long totalItems) {
    }

    UUID merchantIdOf(UUID userId) {
        return merchants.merchantIdOwnedBy(userId)
                .orElseThrow(() -> new NotFoundException("No store for this account"));
    }

    /**
     * What a merchant sends when creating or changing a product. {@code imageKey} is null for "no photo".
     */
    record ProductDraft(String name, String description, long pricePaise, boolean listed, String imageKey) {
    }

    /**
     * Product and its (empty) stock row are created in one transaction. The shared demo store cannot add
     * products: anyone can sign in to it, and new products would appear to every visitor.
     */
    @Transactional
    ProductWithStock create(AuthenticatedUser actor, ProductDraft draft) {
        if (demoAccounts.isDemoAccount(actor)) {
            throw new ForbiddenException(DEMO_LOCKED);
        }
        requireKnownImage(draft.imageKey());
        UUID merchantId = merchantIdOf(actor.id());
        Product product = products.save(Product.create(merchantId, draft.name().trim(), draft.description().trim(),
                draft.pricePaise(), draft.listed(), draft.imageKey(), clock.instant()));
        stockLedger.openStock(product.getId(), merchantId);
        return new ProductWithStock(product, StockLevel.NONE);
    }

    /**
     * The shared demo store may change price and listing (harmless, and part of trying the merchant
     * side), but not the name, description or photo that every visitor sees.
     */
    @Transactional
    ProductWithStock update(AuthenticatedUser actor, UUID productId, ProductDraft draft) {
        requireKnownImage(draft.imageKey());
        Product product = products.findByIdAndMerchantId(productId, merchantIdOf(actor.id()))
                .orElseThrow(() -> new NotFoundException("Product not found"));
        String name = draft.name().trim();
        String description = draft.description().trim();
        if (demoAccounts.isDemoAccount(actor)
                && (!name.equals(product.getName()) || !description.equals(product.getDescription())
                    || !Objects.equals(draft.imageKey(), product.getImageKey()))) {
            throw new ForbiddenException(DEMO_LOCKED);
        }
        product.update(name, description, draft.pricePaise(), draft.listed(), draft.imageKey(), clock.instant());
        return new ProductWithStock(product, stockLedger.levels(List.of(productId)).getOrDefault(productId, StockLevel.NONE));
    }

    @Transactional(readOnly = true)
    List<ProductWithStock> listOwn(UUID merchantId) {
        List<Product> own = products.findByMerchantIdOrderByCreatedAtDesc(merchantId);
        Map<UUID, StockLevel> levels = stockLedger.levels(own.stream().map(Product::getId).toList());
        return own.stream()
                .map(p -> new ProductWithStock(p, levels.getOrDefault(p.getId(), StockLevel.NONE)))
                .toList();
    }

    /**
     * What customers see: listed products of ACTIVE merchants only. Pending and suspended merchants'
     * products are hidden (MVP decision for PRD open question 8).
     */
    @Transactional(readOnly = true)
    CustomerPage browse(String query, int page, int size) {
        Set<UUID> active = merchants.activeMerchantIds();
        if (active.isEmpty()) {
            return new CustomerPage(List.of(), page, size, 0);
        }
        PageRequest pageRequest = PageRequest.of(page, size);
        Page<Product> result = StringUtils.hasText(query)
                ? products.browseByName(active, likePattern(query), pageRequest)
                : products.browse(active, pageRequest);
        return new CustomerPage(toCustomerViews(result.getContent()), page, size, result.getTotalElements());
    }

    @Transactional(readOnly = true)
    CustomerView getVisible(UUID productId) {
        Product product = products.findById(productId)
                .filter(Product::isListed)
                .filter(p -> merchants.activeMerchantIds().contains(p.getMerchantId()))
                .orElseThrow(() -> new NotFoundException("Product not found"));
        return toCustomerViews(List.of(product)).getFirst();
    }

    private List<CustomerView> toCustomerViews(List<Product> page) {
        Map<UUID, String> names = merchants.namesOf(page.stream().map(Product::getMerchantId).distinct().toList());
        Map<UUID, StockLevel> levels = stockLedger.levels(page.stream().map(Product::getId).toList());
        return page.stream()
                .map(p -> new CustomerView(p, names.getOrDefault(p.getMerchantId(), ""),
                        levels.getOrDefault(p.getId(), StockLevel.NONE).available()))
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, ProductSnapshot> snapshots(Collection<UUID> productIds) {
        if (productIds.isEmpty()) {
            return Map.of();
        }
        List<Product> found = products.findAllById(productIds);
        Set<UUID> active = merchants.activeMerchantIds();
        Map<UUID, String> names = merchants.namesOf(found.stream().map(Product::getMerchantId).distinct().toList());
        return found.stream().collect(Collectors.toMap(Product::getId, p -> new ProductSnapshot(
                p.getId(), p.getMerchantId(), names.getOrDefault(p.getMerchantId(), ""), p.getName(),
                p.getPricePaise(), p.isListed() && active.contains(p.getMerchantId()), p.getImageKey())));
    }

    /** "50% off_sale" must match those characters literally, not as LIKE wildcards. */
    static String likePattern(String query) {
        String escaped = query.trim().toLowerCase(Locale.ROOT)
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
        return "%" + escaped + "%";
    }
}
