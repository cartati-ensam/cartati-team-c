-- =============================================================================
-- issuer-service · module authorization · issuer_db · V6: cash deposits at the counter (CFL-156, ISS-04)
--
-- An agent (or an admin) records cash brought by a cardholder: POST /api/issuer/accounts/{id}/deposits.
-- In ONE transaction, under the account lock: the balance goes up, one row here, one ledger line.
--
--   created_by       the agent who took the cash: X-User-Id of the call (users_db.users.id, no FK)
--   idempotency_key  Idempotency-Key header: the same deposit sent twice credits once
--   currency         the currency of the deposit, always the account's (MAD for now)
--
-- ledger_entries gets the type DEPOSIT, operation_id = deposits.id, transaction_id NULL.
-- Like TOPUP, a DEPOSIT is not in the clearing file: reconciliation does not read it.
--
-- Never edit this file once merged: every later change goes in V7__, V8__ ...
-- =============================================================================

CREATE TABLE deposits (
    id               UUID         PRIMARY KEY,
    account_id       UUID         NOT NULL REFERENCES accounts (id),
    amount_cents     BIGINT       NOT NULL CHECK (amount_cents > 0),
    currency         CHAR(3)      NOT NULL CHECK (currency ~ '^[A-Z]{3}$'),
    label            VARCHAR(100),
    created_by       UUID         NOT NULL,
    idempotency_key  VARCHAR(64)  NOT NULL,
    created_at       TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uq_deposits_idempotency_key UNIQUE (idempotency_key)
);
CREATE INDEX idx_deposits_account ON deposits (account_id, created_at);

ALTER TABLE ledger_entries DROP CONSTRAINT ledger_entries_entry_type_check;
ALTER TABLE ledger_entries ADD CONSTRAINT ledger_entries_entry_type_check
    CHECK (entry_type IN ('DEBIT', 'REVERSAL', 'REFUND', 'TOPUP', 'DEPOSIT'));
