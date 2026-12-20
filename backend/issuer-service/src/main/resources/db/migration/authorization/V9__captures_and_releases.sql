-- =============================================================================
-- issuer-service · module authorization · issuer_db · V9: the end of a reservation (CFL-159)
--
-- An approved payment only reserves its amount (hold_cents). Two new ledger lines end the reservation, both with
-- operation_id = transactionId, so UNIQUE (operation_id, entry_type) allows each of them once per payment:
--
--   CAPTURE  the payment is in the clearing file: balance_cents goes down by the captured amount
--   RELEASE  money that will never be captured: the whole reservation after cartati.issuer.hold-expiry,
--            or the rest of a partial capture
--
--   DEBIT = REVERSAL, or CAPTURE + RELEASE      once the reservation is over
--
-- The authorization stays AUTORISEE after a CAPTURE (refunds need it) and becomes ANNULEE when all is released.
--
-- Never edit this file once merged: every later change goes in V10__, V11__ ...
-- =============================================================================

ALTER TABLE ledger_entries DROP CONSTRAINT ledger_entries_entry_type_check;
ALTER TABLE ledger_entries ADD CONSTRAINT ledger_entries_entry_type_check
    CHECK (entry_type IN ('DEBIT', 'REVERSAL', 'CAPTURE', 'RELEASE', 'REFUND', 'TOPUP', 'TOPUP_DEBIT', 'DEPOSIT'));
