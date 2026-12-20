-- Identity module: user accounts. Tables are prefixed with their owning module.

CREATE TABLE identity_user_account (
    id            UUID         NOT NULL,
    email         VARCHAR(320) NOT NULL,
    password_hash VARCHAR(200) NOT NULL,
    display_name  VARCHAR(100) NOT NULL,
    role          VARCHAR(20)  NOT NULL,
    created_at    TIMESTAMPTZ  NOT NULL,
    CONSTRAINT identity_user_account_pk PRIMARY KEY (id),
    CONSTRAINT identity_user_account_role_ck CHECK (role IN ('CUSTOMER', 'MERCHANT', 'ADMIN')),
    -- Emails are stored lower-cased by the application; the check makes that a database guarantee.
    CONSTRAINT identity_user_account_email_lower_ck CHECK (email = lower(email))
);

CREATE UNIQUE INDEX identity_user_account_email_ux ON identity_user_account (email);
