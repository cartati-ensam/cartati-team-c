-- =============================================================================
-- issuer-service · module authorization · issuer_db · V7: top-up of a prepaid card (CFL-121, ISS-03)
--
-- The cardholder moves money from a current account to a prepaid card:
-- POST /api/issuer/prepaid/{cardId}/topup. In ONE transaction, both accounts locked:
-- the source goes down, the prepaid account goes up, one row here, two ledger lines.
--
--   source_account_id  the current account debited (topups.account_id is the prepaid account credited)
--   currency           the currency of the top-up, always the one of both accounts (MAD for now)
--
-- topups.id = the Idempotency-Key (contract topUpPrepaid: "Idempotency-Key is the topupId").
-- NOT NULL without default: no top-up exists yet (nothing wrote this table before this ticket).
--
-- ledger_entries: one line per account, same operation_id = topups.id. UNIQUE (operation_id, entry_type)
-- needs two types: TOPUP (prepaid account, money in) and TOPUP_DEBIT (source account, money out).
-- Like TOPUP, a TOPUP_DEBIT is not in the clearing file: reconciliation does not read it.
--
-- Never edit this file once merged: every later change goes in V8__, V9__ ...
-- =============================================================================

ALTER TABLE topups
    ADD COLUMN source_account_id UUID    NOT NULL REFERENCES accounts (id),
    ADD COLUMN currency          CHAR(3) NOT NULL;

ALTER TABLE topups
    ADD CONSTRAINT chk_topups_currency CHECK (currency ~ '^[A-Z]{3}$'),
    ADD CONSTRAINT chk_topups_two_accounts CHECK (source_account_id <> account_id);

CREATE INDEX idx_topups_source_account ON topups (source_account_id);

ALTER TABLE ledger_entries ALTER COLUMN entry_type TYPE VARCHAR(12);   -- TOPUP_DEBIT is 11 characters
ALTER TABLE ledger_entries DROP CONSTRAINT ledger_entries_entry_type_check;
ALTER TABLE ledger_entries ADD CONSTRAINT ledger_entries_entry_type_check
    CHECK (entry_type IN ('DEBIT', 'REVERSAL', 'REFUND', 'TOPUP', 'TOPUP_DEBIT', 'DEPOSIT'));
