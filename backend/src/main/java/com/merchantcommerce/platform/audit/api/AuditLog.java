package com.merchantcommerce.platform.audit.api;

import java.util.UUID;

/** Records administrator actions (PRD: admin actions are auditable). */
public interface AuditLog {

    /**
     * Appends one audit record. Must be called inside the transaction that performs the action
     * (enforced with {@code Propagation.MANDATORY}), so the action and its record commit or roll
     * back together: there is never an action without a record, or a record of an action that
     * did not happen.
     */
    void recordAdminAction(UUID actorUserId, String action, String targetType, UUID targetId);
}
