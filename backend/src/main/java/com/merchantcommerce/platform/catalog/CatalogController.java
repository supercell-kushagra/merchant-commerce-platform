package com.merchantcommerce.platform.catalog;

import java.util.List;
import java.util.UUID;

import com.merchantcommerce.platform.catalog.ProductService.CustomerView;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Public product browsing: no login needed to look around (GET only, see SecurityConfig). */
@RestController
@RequestMapping("/api/catalog/products")
class CatalogController {

    private final ProductService productService;

    CatalogController(ProductService productService) {
        this.productService = productService;
    }

    record ProductCard(String id, String name, String description, long pricePaise, String imageKey,
                       String merchantId, String merchantName, int available) {
        static ProductCard of(CustomerView view) {
            return new ProductCard(view.product().getId().toString(), view.product().getName(),
                    view.product().getDescription(), view.product().getPricePaise(), view.product().getImageKey(),
                    view.product().getMerchantId().toString(), view.merchantName(), view.available());
        }
    }

    record ProductPage(List<ProductCard> items, int page, int size, long totalItems) {
    }

    @GetMapping
    ProductPage browse(@RequestParam(required = false) @Size(max = 100) String q,
                       @RequestParam(defaultValue = "0") @Min(0) @Max(10_000) int page,
                       @RequestParam(defaultValue = "20") @Min(1) @Max(50) int size) {
        var result = productService.browse(q, page, size);
        return new ProductPage(result.items().stream().map(ProductCard::of).toList(),
                result.page(), result.size(), result.totalItems());
    }

    /** The photo library merchants pick from. */
    @GetMapping("/images")
    List<String> images() {
        return ProductImages.KEYS;
    }

    @GetMapping("/{productId}")
    ProductCard get(@PathVariable UUID productId) {
        return ProductCard.of(productService.getVisible(productId));
    }
}
