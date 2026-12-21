package com.merchantcommerce.platform.catalog;

import java.util.List;
import java.util.Set;

/**
 * The marketplace's product photo library. Each key is served by the frontend as
 * {@code /product-images/<key>.webp} (CC0 photos, credited in that folder's CREDITS.md). Products store
 * a key from this list, never a free-form URL.
 */
final class ProductImages {

    static final List<String> KEYS = List.of(
            "assam-tea", "calathea-pot", "coffee-beans-dark", "coffee-beans-light", "coffee-beans-tray",
            "copper-kettle", "cushion-blush", "cushion-patchwork", "cushion-plum", "cushion-tree",
            "cushion-velvet", "floral-teapot", "green-dinner-set", "haworthia-pot", "jade-pot", "masala-chai",
            "pendant-lamp", "pothos-pot", "rattan-basket", "red-cup-saucer", "ring-vase", "sage-teapot",
            "sand-dinnerware", "stoneware-mug");

    private static final Set<String> ALLOWED = Set.copyOf(KEYS);

    private ProductImages() {
    }

    static boolean isAllowed(String key) {
        return key == null || ALLOWED.contains(key);
    }
}
