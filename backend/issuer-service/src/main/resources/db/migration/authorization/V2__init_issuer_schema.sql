-- =============================================================================
-- issuer-auth-service · issuer_db · V2: initial schema (CFL-36)
-- Source: cartati-platform/docs/database/CARTATI_database_v2.pdf (v2.1), page P5.
--
-- Rules applied to every table:
--   - ids are UUID; card_id and the other services' data are plain columns,
--     never foreign keys across databases (card_id -> card_db.cards.id)
--   - money is BIGINT cents, never FLOAT / DOUBLE
--   - dates are TIMESTAMPTZ in UTC
--   - tables and columns of the PDF, plus 8 columns validated by Team C (marked "added"):
--     authorizations.authorization_code / pan_masked / currency / merchant_id / updated_at,
--     card_snapshots.sequence / created_at, daily_spend.created_at
--   - no PAN, no CVV here. The OTP only as a hash (code_hash)
--   - every money movement has a UNIQUE key: a duplicate is never applied twice
--
-- Never edit this file once merged: every later change goes in V3__, V4__ ...
-- =============================================================================

-- The money of a cardholder. The ONLY place in CARTATI that holds a balance.
-- Balance check + debit happen in ONE local transaction protected by version
-- (@Version) or SELECT ... FOR UPDATE: two simultaneous payments cannot both
-- spend the same money.
CREATE TABLE accounts (
    id             UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    account_type   VARCHAR(8)  NOT NULL CHECK (account_type IN ('CHECKING', 'PREPAID')),
    balance_cents  BIGINT      NOT NULL DEFAULT 0,
    hold_cents     BIGINT      NOT NULL DEFAULT 0 CHECK (hold_cents >= 0),   -- reserved, not yet captured
    version        BIGINT      NOT NULL DEFAULT 0,                           -- optimistic lock (@Version)
    created_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    -- A prepaid card has no overdraft: the database refuses it even if the code forgets.
    CONSTRAINT chk_accounts_prepaid_no_overdraft
        CHECK (account_type <> 'PREPAID' OR balance_cents >= 0)
);

-- One row per payment received from the switch. PK = transaction_id: the same
-- request received twice finds this row and returns the stored answer (no second debit).
-- A reversal that arrives BEFORE its authorization is stored here as ANNULEE with
-- no amount: the late authorization then finds it and is refused.
CREATE TABLE authorizations (
    transaction_id      UUID        PRIMARY KEY,                     -- created by acquirer-service, unchanged
    idempotency_key     VARCHAR(64) UNIQUE,
    account_id          UUID        REFERENCES accounts (id),        -- NULL: card unknown, or early reversal
    card_id             UUID,                                        -- card_db.cards.id (reference, no FK)
    amount_cents        BIGINT      CHECK (amount_cents > 0),        -- NULL only for an early reversal
    currency            CHAR(3)     CHECK (currency ~ '^[A-Z]{3}$'), -- added: needed by card.operation.recorded
    merchant_id         VARCHAR(64),                                 -- added: card.operation.recorded and refunds
    pan_masked          VARCHAR(19) CHECK (pan_masked ~ '^[0-9]{4,6}\*+[0-9]{4}$'),   -- added: maskedPan of the response, never the full PAN
    status              VARCHAR(12) NOT NULL
                                    CHECK (status IN ('OTP_REQUIRED', 'AUTORISEE', 'REFUSEE', 'ANNULEE')),
    refusal_code        VARCHAR(20) CHECK (refusal_code IN ('SOLDE_INSUFFISANT', 'CARTE_BLOQUEE', 'CARTE_EXPIREE',
                                                            'PLAFOND_DEPASSE', 'OTP_INVALIDE', 'SUSPICION_FRAUDE',
                                                            'BANQUE_INDISPONIBLE')),
    authorization_code  VARCHAR(12),                                 -- added: returned again to a duplicate request
    otp_required        BOOLEAN     NOT NULL DEFAULT FALSE,
    version             BIGINT      NOT NULL DEFAULT 0,              -- optimistic lock (@Version)
    created_at          TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at          TIMESTAMPTZ NOT NULL DEFAULT now(),          -- added: last status change
    -- a refusal code exactly when refused
    CONSTRAINT chk_authorizations_refusal_code
        CHECK ((status = 'REFUSEE') = (refusal_code IS NOT NULL)),
    -- an approved payment always has its code (kept if it is reversed later)
    CONSTRAINT chk_authorizations_authorization_code
        CHECK (status <> 'AUTORISEE' OR authorization_code IS NOT NULL),
    -- only an early reversal may have no amount
    CONSTRAINT chk_authorizations_amount
        CHECK (amount_cents IS NOT NULL OR status = 'ANNULEE')
);
CREATE INDEX idx_authorizations_account ON authorizations (account_id);
CREATE INDEX idx_authorizations_card ON authorizations (card_id, created_at);

-- Every movement of money on an account. Read by reconciliation-service (through the API)
-- and compared with the clearing file on (operation_id, entry_type).
--   operation_id = transaction_id for DEBIT and REVERSAL, refund_id for REFUND, topups.id for TOPUP
CREATE TABLE ledger_entries (
    id              UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    account_id      UUID        NOT NULL REFERENCES accounts (id),
    transaction_id  UUID,                                            -- NULL for a TOPUP
    operation_id    UUID        NOT NULL,
    entry_type      VARCHAR(8)  NOT NULL CHECK (entry_type IN ('DEBIT', 'REVERSAL', 'REFUND', 'TOPUP')),
    amount_cents    BIGINT      NOT NULL CHECK (amount_cents > 0),   -- always positive: direction comes from entry_type
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    -- the same debit / reversal / refund / top-up is written once, whatever the retries
    CONSTRAINT uq_ledger_entries_operation UNIQUE (operation_id, entry_type)
);
CREATE INDEX idx_ledger_entries_account ON ledger_entries (account_id, created_at);
CREATE INDEX idx_ledger_entries_created ON ledger_entries (created_at);     -- "entries of the day" for reconciliation
CREATE INDEX idx_ledger_entries_tx ON ledger_entries (transaction_id);

-- One-time code of an online payment (simplified 3-D Secure). Stored as a hash only,
-- at most 3 attempts, short life.
CREATE TABLE otp_challenges (
    id              UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    transaction_id  UUID         NOT NULL REFERENCES authorizations (transaction_id),
    code_hash       VARCHAR(100) NOT NULL,                           -- HMAC or BCrypt of the code, never the code
    attempts        SMALLINT     NOT NULL DEFAULT 0 CHECK (attempts BETWEEN 0 AND 3),
    expires_at      TIMESTAMPTZ  NOT NULL,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX idx_otp_challenges_tx ON otp_challenges (transaction_id);

-- What a card spent on a given day. Daily limit = this row; monthly limit = sum of the month.
-- Updated in the same transaction as the debit.
CREATE TABLE daily_spend (
    card_id       UUID        NOT NULL,                              -- card_db.cards.id (reference, no FK)
    spend_date    DATE        NOT NULL,                              -- UTC day
    amount_cents  BIGINT      NOT NULL DEFAULT 0 CHECK (amount_cents >= 0),
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),                -- added: every table has created_at
    PRIMARY KEY (card_id, spend_date)
);

-- Top-up of a prepaid card. idempotency_key: the same top-up sent twice credits once.
CREATE TABLE topups (
    id               UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    card_id          UUID        NOT NULL,                           -- card_db.cards.id (reference, no FK)
    account_id       UUID        NOT NULL REFERENCES accounts (id),
    amount_cents     BIGINT      NOT NULL CHECK (amount_cents > 0),
    idempotency_key  VARCHAR(64) NOT NULL UNIQUE,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_topups_account ON topups (account_id);

-- Copy of a card's LIMITS, fed by the event card.status.changed (card-service).
-- No status and no expiry here on purpose: they are asked LIVE to card-service for
-- every authorization, so a blocked card is never accepted on stale data.
CREATE TABLE card_snapshots (
    card_id              UUID        PRIMARY KEY,                    -- card_db.cards.id (reference, no FK)
    account_id           UUID        NOT NULL,                       -- the account the card debits
    daily_limit_cents    BIGINT      NOT NULL CHECK (daily_limit_cents >= 0),
    monthly_limit_cents  BIGINT      NOT NULL CHECK (monthly_limit_cents >= 0),
    max_balance_cents    BIGINT      CHECK (max_balance_cents >= 0), -- PREPAID only
    sequence             BIGINT      NOT NULL CHECK (sequence >= 0), -- added: cards.version of the event, an older event is ignored
    created_at           TIMESTAMPTZ NOT NULL DEFAULT now(),         -- added: every table has created_at
    updated_at           TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_card_snapshots_account ON card_snapshots (account_id);

-- Events already consumed (eventId): a message delivered twice is applied once.
CREATE TABLE processed_events (
    event_id      UUID        PRIMARY KEY,
    processed_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- Outbox: written in the same transaction as the decision or the ledger entry, then
-- published to RabbitMQ (card.operation.recorded). The payload carries the cardId,
-- never the PAN, CVV or OTP.
CREATE TABLE outbox_events (
    id            UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    event_type    VARCHAR(64) NOT NULL,
    payload       JSONB       NOT NULL,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    published_at  TIMESTAMPTZ                            -- NULL = still to publish
);
CREATE INDEX idx_outbox_events_unpublished ON outbox_events (created_at) WHERE published_at IS NULL;
