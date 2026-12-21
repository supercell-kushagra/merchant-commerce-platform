package com.merchantcommerce.platform.merchant.api;

import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** Read-only questions other modules ask about merchants. */
public interface MerchantDirectory {

    /** The store owned by this user account, if the user is a merchant. */
    Optional<UUID> merchantIdOwnedBy(UUID userId);

    /** IDs of merchants whose products customers may currently see and buy. */
    Set<UUID> activeMerchantIds();

    /** How many stores are in each status, for the admin dashboard. */
    Map<MerchantStatus, Long> countByStatus();

    /** Store names for display, keyed by merchant ID. Unknown IDs are left out. */
    Map<UUID, String> namesOf(Collection<UUID> merchantIds);
}
