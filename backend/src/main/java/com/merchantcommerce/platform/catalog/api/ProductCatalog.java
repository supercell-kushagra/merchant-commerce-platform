package com.merchantcommerce.platform.catalog.api;

import java.util.Collection;
import java.util.Map;
import java.util.UUID;

public interface ProductCatalog {

    /** Current state of these products. Unknown IDs are left out of the map. */
    Map<UUID, ProductSnapshot> snapshots(Collection<UUID> productIds);
}
