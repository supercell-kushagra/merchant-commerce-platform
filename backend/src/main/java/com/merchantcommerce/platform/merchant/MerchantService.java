package com.merchantcommerce.platform.merchant;

import java.time.Clock;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import com.merchantcommerce.platform.audit.api.AuditLog;
import com.merchantcommerce.platform.common.web.NotFoundException;
import com.merchantcommerce.platform.identity.api.AccountRegistration;
import com.merchantcommerce.platform.identity.api.AuthenticatedUser;
import com.merchantcommerce.platform.merchant.api.MerchantDirectory;
import com.merchantcommerce.platform.merchant.api.MerchantStatus;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class MerchantService implements MerchantDirectory {

    static final String AUDIT_TARGET = "MERCHANT";

    private final MerchantRepository merchants;
    private final AccountRegistration accountRegistration;
    private final AuditLog auditLog;
    private final Clock clock;

    MerchantService(MerchantRepository merchants, AccountRegistration accountRegistration, AuditLog auditLog, Clock clock) {
        this.merchants = merchants;
        this.accountRegistration = accountRegistration;
        this.auditLog = auditLog;
        this.clock = clock;
    }

    /**
     * Creates the merchant login account and its PENDING store in ONE transaction: if creating the
     * store failed, the account is rolled back too, so there is never a merchant login without a store.
     */
    @Transactional
    Merchant apply(String email, String password, String displayName, String storeName) {
        AuthenticatedUser owner = accountRegistration.registerMerchantAccount(email, password, displayName);
        return merchants.save(Merchant.apply(owner.id(), storeName.trim(), clock.instant()));
    }

    @Transactional(readOnly = true)
    Merchant ownStore(UUID ownerUserId) {
        return merchants.findByOwnerUserId(ownerUserId)
                .orElseThrow(() -> new NotFoundException("No store for this account"));
    }

    @Transactional(readOnly = true)
    List<Merchant> listAll() {
        return merchants.findAllByOrderByCreatedAtDesc();
    }

    /**
     * Locks the merchant row, applies the transition and writes the audit record in the same
     * transaction. Repeating an action that already took effect changes nothing and is not audited again.
     */
    @Transactional
    Merchant activate(UUID merchantId, UUID adminUserId) {
        Merchant merchant = lock(merchantId);
        if (merchant.activate(clock.instant())) {
            auditLog.recordAdminAction(adminUserId, "MERCHANT_ACTIVATED", AUDIT_TARGET, merchantId);
        }
        return merchant;
    }

    @Transactional
    Merchant suspend(UUID merchantId, UUID adminUserId) {
        Merchant merchant = lock(merchantId);
        if (merchant.suspend(clock.instant())) {
            auditLog.recordAdminAction(adminUserId, "MERCHANT_SUSPENDED", AUDIT_TARGET, merchantId);
        }
        return merchant;
    }

    private Merchant lock(UUID merchantId) {
        return merchants.findForUpdateById(merchantId)
                .orElseThrow(() -> new NotFoundException("Merchant not found"));
    }

    // --- MerchantDirectory (used by other modules) ---

    @Override
    @Transactional(readOnly = true)
    public Optional<UUID> merchantIdOwnedBy(UUID userId) {
        return merchants.findByOwnerUserId(userId).map(Merchant::getId);
    }

    @Override
    @Transactional(readOnly = true)
    public Map<MerchantStatus, Long> countByStatus() {
        Map<MerchantStatus, Long> counts = new EnumMap<>(MerchantStatus.class);
        for (MerchantStatus status : MerchantStatus.values()) {
            counts.put(status, merchants.countByStatus(status));
        }
        return counts;
    }

    @Override
    @Transactional(readOnly = true)
    public Set<UUID> activeMerchantIds() {
        return new HashSet<>(merchants.findIdsByStatus(MerchantStatus.ACTIVE));
    }

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, String> namesOf(Collection<UUID> merchantIds) {
        if (merchantIds.isEmpty()) {
            return Map.of();
        }
        return merchants.findByIdIn(merchantIds).stream()
                .collect(Collectors.toMap(Merchant::getId, Merchant::getName));
    }
}
