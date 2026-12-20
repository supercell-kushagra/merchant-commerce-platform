package com.merchantcommerce.platform.audit;

import java.time.Clock;
import java.util.UUID;

import com.merchantcommerce.platform.audit.api.AuditLog;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Append-only: this module only ever inserts audit rows, never updates or deletes them. */
@Service
class AdminActionRecorder implements AuditLog {

    private final JdbcClient jdbc;
    private final Clock clock;

    AdminActionRecorder(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void recordAdminAction(UUID actorUserId, String action, String targetType, UUID targetId) {
        jdbc.sql("""
                INSERT INTO audit_admin_action (id, actor_user_id, action, target_type, target_id, created_at)
                VALUES (:id, :actor, :action, :targetType, :targetId, :createdAt)
                """)
            .param("id", UUID.randomUUID())
            .param("actor", actorUserId)
            .param("action", action)
            .param("targetType", targetType)
            .param("targetId", targetId)
            .param("createdAt", java.sql.Timestamp.from(clock.instant()))
            .update();
    }
}
