-- =============================================================================
-- issuer-service · module authorization · issuer_db · V4: who owns an account (CFL-75)
--
-- Why: the cardholder app reads a balance with GET /api/issuer/accounts/{accountId}.
-- The issuer must answer 403 when the account is not the caller's, so it has to
-- know the owner. Accounts are opened by an agent at the bank (POST /api/issuer/accounts),
-- and the bank keeps who opened each one.
--
--   owner_user_id    the cardholder (users_db.users.id = card_db.card_holders.user_id, no FK)
--   agent_id         the agent (or admin) who opened the account: the X-User-Id of the call
--   currency         the currency of the balance; MAD only for now (one bank, one currency)
--   status           ACTIVE or CLOSED
--   idempotency_key  Idempotency-Key header of the opening: an agent who retries gets the same account
--
-- NOT NULL without default for owner_user_id and agent_id: no account exists yet
-- (nothing created accounts before this ticket), and an account without owner is refused.
--
-- Never edit this file once merged: every later change goes in V5__, V6__ ...
-- =============================================================================

ALTER TABLE accounts
    ADD COLUMN owner_user_id   UUID        NOT NULL,
    ADD COLUMN agent_id        UUID        NOT NULL,
    ADD COLUMN currency        CHAR(3)     NOT NULL DEFAULT 'MAD',
    ADD COLUMN status          VARCHAR(8)  NOT NULL DEFAULT 'ACTIVE',
    ADD COLUMN idempotency_key VARCHAR(64);

ALTER TABLE accounts
    ADD CONSTRAINT chk_accounts_currency CHECK (currency ~ '^[A-Z]{3}$'),
    ADD CONSTRAINT chk_accounts_status CHECK (status IN ('ACTIVE', 'CLOSED')),
    -- the same opening, retried, creates one account
    ADD CONSTRAINT uq_accounts_idempotency_key UNIQUE (idempotency_key);

CREATE INDEX idx_accounts_owner ON accounts (owner_user_id);
