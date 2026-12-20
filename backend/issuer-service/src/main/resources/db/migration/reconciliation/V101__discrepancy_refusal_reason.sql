-- =============================================================================
-- issuer-service · module reconciliation · issuer_db · V101: why a capture was not debited (CFL-160)
--
-- Each CAPTURE line of the clearing file is debited by the authorization module, which may refuse it. The refused
-- line is already a discrepancy (MISSING_AT_ISSUER or AMOUNT_MISMATCH); this column says why.
-- NULL: nothing was refused (refund, operation missing at clearing), or a report written before this migration.
--
-- Never edit this file once merged: every later change goes in V102__, V103__ ...
-- =============================================================================

ALTER TABLE discrepancies
    ADD COLUMN refusal_reason VARCHAR(23),
    ADD CONSTRAINT ck_discrepancies_refusal_reason CHECK (refusal_reason IN (
        'UNKNOWN_PAYMENT', 'NOT_APPROVED', 'REVERSED', 'RELEASED', 'ABOVE_AUTHORIZED_AMOUNT', 'OTHER_CURRENCY',
        'OTHER_AMOUNT')),
    -- only a CAPTURE line of the file can be refused
    ADD CONSTRAINT ck_discrepancies_refused_capture CHECK (
        refusal_reason IS NULL OR (record_type = 'CAPTURE' AND kind <> 'MISSING_AT_CLEARING'));
