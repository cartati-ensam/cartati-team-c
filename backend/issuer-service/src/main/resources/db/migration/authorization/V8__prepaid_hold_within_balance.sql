-- =============================================================================
-- issuer-service · module authorization · issuer_db · V8: a prepaid card never spends more than it has (CFL-122)
--
-- An approved payment does not move the balance: it raises hold_cents, until the capture. V2 only refuses a
-- negative BALANCE, so a wrong hold (balance 500, hold 700) was accepted here and would have become a negative
-- balance at the capture. The code already refuses it (Account.reserve); the database now does too.
--
--   available = balance_cents - hold_cents   never below 0 on a PREPAID account
--
-- V2 already checks hold_cents >= 0, so this rule also means balance_cents >= 0. The V2 constraint stays.
-- The capture must lower balance_cents and hold_cents in the SAME UPDATE: a CHECK is verified row by row.
-- CHECKING accounts are not concerned: there, only the code decides (an overdraft may be allowed one day).
--
-- Never edit this file once merged: every later change goes in V9__, V10__ ...
-- =============================================================================

ALTER TABLE accounts
    ADD CONSTRAINT chk_accounts_prepaid_hold_within_balance
        CHECK (account_type <> 'PREPAID' OR hold_cents <= balance_cents);
