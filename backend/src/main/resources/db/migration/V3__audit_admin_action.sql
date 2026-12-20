-- Audit module: append-only log of administrator actions. Rows are written inside the same
-- transaction as the action they describe, so an action and its audit record commit together.

CREATE TABLE audit_admin_action (
    id            UUID         NOT NULL,
    actor_user_id UUID         NOT NULL,
    action        VARCHAR(60)  NOT NULL,
    target_type   VARCHAR(40)  NOT NULL,
    target_id     UUID         NOT NULL,
    created_at    TIMESTAMPTZ  NOT NULL,
    CONSTRAINT audit_admin_action_pk PRIMARY KEY (id)
);

CREATE INDEX audit_admin_action_target_ix ON audit_admin_action (target_type, target_id, created_at);
