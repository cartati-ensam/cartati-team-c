-- =============================================================================
-- issuer-service · module authorization · issuer_db · V10: closing a prepaid account (CFL-123)
--
-- card-service calls POST /internal/v1/accounts/{accountId}/close (contract issuer-service.provides-to.card-service).
-- In ONE transaction: the account(s) locked, the balance paid out, the account CLOSED, one row here, the ledger.
--
-- account_closures: one row per closed account (primary key = the account), so a second call finds it and gives
-- back the same answer without paying twice.
--   payout             TRANSFER to target_account_id (a current account of the same holder), or CASH at the counter
--   paid_out_cents     the whole balance at the closing, 0 allowed (an empty card)
--
-- ledger_entries, operation_id = the closed account id, only when something is paid out (amounts are > 0):
--   CLOSURE_PAYOUT  on the prepaid account, money out
--   CLOSURE_CREDIT  on the current account, money in (TRANSFER only)
-- Like the top-ups, not in the clearing file: the reconciliation does not read them.
--
-- Never edit this file once merged: every later change goes in V11__, V12__ ...
-- =============================================================================

CREATE TABLE account_closures (
    account_id         UUID        PRIMARY KEY REFERENCES accounts (id),
    card_id            UUID        NOT NULL,                                  -- card_db.cards.id (no FK)
    payout             VARCHAR(8)  NOT NULL CHECK (payout IN ('TRANSFER', 'CASH')),
    paid_out_cents     BIGINT      NOT NULL CHECK (paid_out_cents >= 0),
    currency           CHAR(3)     NOT NULL CHECK (currency ~ '^[A-Z]{3}$'),
    target_account_id  UUID        REFERENCES accounts (id),
    closed_at          TIMESTAMPTZ NOT NULL,
    CONSTRAINT chk_account_closures_target
        CHECK ((payout = 'TRANSFER') = (target_account_id IS NOT NULL)),
    CONSTRAINT chk_account_closures_two_accounts
        CHECK (target_account_id IS NULL OR target_account_id <> account_id)
);

CREATE INDEX idx_account_closures_target ON account_closures (target_account_id);

ALTER TABLE ledger_entries ALTER COLUMN entry_type TYPE VARCHAR(16);   -- CLOSURE_PAYOUT is 14 characters
ALTER TABLE ledger_entries DROP CONSTRAINT ledger_entries_entry_type_check;
ALTER TABLE ledger_entries ADD CONSTRAINT ledger_entries_entry_type_check
    CHECK (entry_type IN ('DEBIT', 'REVERSAL', 'CAPTURE', 'RELEASE', 'REFUND', 'TOPUP', 'TOPUP_DEBIT', 'DEPOSIT',
                          'CLOSURE_PAYOUT', 'CLOSURE_CREDIT'));
