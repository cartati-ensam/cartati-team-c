-- =============================================================================
-- card-service · card_db · V2: initial schema (CFL-37)
-- Source: cartati-platform/docs/database/CARTATI_database_v2.pdf (v2.1), page P6.
--
-- Rules applied to every table:
--   - ids are UUID; references to other services' data (users, issuer accounts,
--     merchants) are plain columns, never foreign keys across databases
--   - money is BIGINT cents, never FLOAT / DOUBLE
--   - created_at TIMESTAMPTZ in UTC
--   - the card number is stored ENCRYPTED (pan_encrypted) and as an HMAC
--     (pan_hash); the CVV only as an HMAC (cvv_hmac): it is compared, never read back
--
-- Never edit this file once merged: every later change goes in V3__, V4__ ...
-- =============================================================================

-- A cardholder. Name, phone and national id live in users_db.users (user-service).
CREATE TABLE card_holders (
    id          UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id     UUID        NOT NULL UNIQUE,            -- users.id (reference, no FK)
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- A card of any product. Blocking takes effect at once: issuer-auth-service asks
-- card-service live (status, CVV, expiry) for every authorization.
CREATE TABLE cards (
    id             UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    holder_id      UUID        NOT NULL REFERENCES card_holders (id),
    product_type   VARCHAR(10) NOT NULL CHECK (product_type IN ('CLASSIC', 'PREPAID', 'VIRTUAL')),
    pan_encrypted  BYTEA       NOT NULL,                -- AES-GCM ciphertext, key outside the DB
    pan_masked     VARCHAR(19) NOT NULL CHECK (pan_masked ~ '^[0-9]{4,6}\*+[0-9]{4}$'),
    pan_hash       CHAR(64)    NOT NULL UNIQUE CHECK (pan_hash ~ '^[0-9a-f]{64}$'),   -- HMAC-SHA256 hex
    cvv_hmac       CHAR(64)    NOT NULL CHECK (cvv_hmac ~ '^[0-9a-f]{64}$'),          -- HMAC-SHA256 hex
    expiry_month   SMALLINT    NOT NULL CHECK (expiry_month BETWEEN 1 AND 12),
    expiry_year    SMALLINT    NOT NULL CHECK (expiry_year BETWEEN 2000 AND 2099),
    status         VARCHAR(10) NOT NULL DEFAULT 'ACTIVE'
                               CHECK (status IN ('ACTIVE', 'BLOCKED', 'OPPOSED', 'CLOSED')),
    account_id     UUID        NOT NULL,                -- issuer_db.accounts.id (reference, no FK)
    version        BIGINT      NOT NULL DEFAULT 0,      -- optimistic lock (@Version)
    created_at     TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_cards_holder ON cards (holder_id);

-- Spending limits of a card. Copied to issuer_db.card_snapshots through card.status.changed.
CREATE TABLE card_limits (
    card_id              UUID        PRIMARY KEY REFERENCES cards (id),
    daily_limit_cents    BIGINT      NOT NULL CHECK (daily_limit_cents >= 0),
    monthly_limit_cents  BIGINT      NOT NULL CHECK (monthly_limit_cents >= 0),
    created_at           TIMESTAMPTZ NOT NULL DEFAULT now(),
    CHECK (daily_limit_cents <= monthly_limit_cents)
);

-- Temporary virtual card, generated from a real card in the cardholder app.
CREATE TABLE virtual_cards (
    card_id           UUID        PRIMARY KEY REFERENCES cards (id),
    parent_card_id    UUID        NOT NULL REFERENCES cards (id),
    single_use        BOOLEAN     NOT NULL DEFAULT TRUE,
    max_amount_cents  BIGINT      NOT NULL CHECK (max_amount_cents > 0),
    merchant_id       VARCHAR(64),                      -- optional: usable at this merchant only
    valid_until       TIMESTAMPTZ NOT NULL,
    created_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
    CHECK (card_id <> parent_card_id)
);
CREATE INDEX idx_virtual_cards_parent ON virtual_cards (parent_card_id);

-- Reloadable prepaid card: its balance lives in issuer_db (PREPAID account, no overdraft).
CREATE TABLE prepaid_cards (
    card_id            UUID        PRIMARY KEY REFERENCES cards (id),
    kyc_level          VARCHAR(10) NOT NULL CHECK (kyc_level IN ('ANONYMOUS', 'VERIFIED')),
    max_balance_cents  BIGINT      NOT NULL CHECK (max_balance_cents >= 0),
    closed_at          TIMESTAMPTZ,                     -- balance refunded at closure
    created_at         TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- Card added to the mobile wallet: the phone keeps only token_ref (token-service), never the PAN.
CREATE TABLE wallet_provisions (
    id          UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    card_id     UUID        NOT NULL REFERENCES cards (id),
    token_ref   VARCHAR(64) NOT NULL UNIQUE,
    status      VARCHAR(10) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'REVOKED')),
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_wallet_provisions_card ON wallet_provisions (card_id);

-- Every status change of a card (who blocked it, when).
CREATE TABLE card_status_history (
    id           UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    card_id      UUID        NOT NULL REFERENCES cards (id),
    from_status  VARCHAR(10) CHECK (from_status IN ('ACTIVE', 'BLOCKED', 'OPPOSED', 'CLOSED')),  -- NULL at issue
    to_status    VARCHAR(10) NOT NULL CHECK (to_status IN ('ACTIVE', 'BLOCKED', 'OPPOSED', 'CLOSED')),
    actor        VARCHAR(64) NOT NULL,                  -- users.id of the person, or SYSTEM
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_card_status_history_card ON card_status_history (card_id, created_at);

-- Cardholder's operation history, fed by the event card.operation.recorded (issuer-auth-service).
-- Keyed by (operation_id, type): the same event received twice is stored once.
--   operation_id = transaction_id for AUTHORIZATION and REVERSAL, refund_id for REFUND, topups.id for TOPUP
CREATE TABLE card_transactions (
    operation_id    UUID        NOT NULL,
    type            VARCHAR(13) NOT NULL CHECK (type IN ('AUTHORIZATION', 'REVERSAL', 'REFUND', 'TOPUP')),
    transaction_id  UUID,                               -- NULL for a TOPUP
    card_id         UUID        NOT NULL REFERENCES cards (id),
    amount_cents    BIGINT      NOT NULL CHECK (amount_cents > 0),
    status          VARCHAR(10) NOT NULL
                                CHECK (status IN ('AUTORISEE', 'REFUSEE', 'ANNULEE', 'REMBOURSEE', 'CREDITEE')),
    occurred_at     TIMESTAMPTZ NOT NULL,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (operation_id, type)
);
CREATE INDEX idx_card_transactions_card ON card_transactions (card_id, occurred_at DESC);
CREATE INDEX idx_card_transactions_tx ON card_transactions (transaction_id);

-- Outbox: written in the same transaction as the business change, then published to RabbitMQ
-- (card.status.changed). The payload never contains the PAN, CVV or OTP.
CREATE TABLE outbox_events (
    id            UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    event_type    VARCHAR(64) NOT NULL,
    payload       JSONB       NOT NULL,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    published_at  TIMESTAMPTZ                            -- NULL = still to publish
);
CREATE INDEX idx_outbox_events_unpublished ON outbox_events (created_at) WHERE published_at IS NULL;

-- Events already consumed (eventId): a message delivered twice is applied once.
CREATE TABLE processed_events (
    event_id      UUID        PRIMARY KEY,
    processed_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);
