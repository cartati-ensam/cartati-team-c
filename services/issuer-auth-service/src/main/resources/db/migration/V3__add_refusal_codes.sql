-- =============================================================================
-- issuer-auth-service · issuer_db · V3: two more refusal codes (CFL-74)
--
-- Why: contracts/common/common.yaml (RefusalCode) has CARTE_INCONNUE and CVV_INVALIDE
-- (decided with P6 in CFL-39). card-service answers UNKNOWN_CARD and CVV_MISMATCH,
-- and the issuer must store the true reason. V2 did not accept these two values,
-- so an unknown card or a wrong CVV could not be recorded.
--
-- The V2 check was written inline on the column, so PostgreSQL named it
-- authorizations_refusal_code_check. It is replaced by a named constraint with
-- the 9 codes of common.yaml.
--
-- Never edit this file once merged: every later change goes in V4__, V5__ ...
-- =============================================================================

ALTER TABLE authorizations DROP CONSTRAINT authorizations_refusal_code_check;

ALTER TABLE authorizations ADD CONSTRAINT chk_authorizations_refusal_code_values
    CHECK (refusal_code IN ('SOLDE_INSUFFISANT', 'CARTE_BLOQUEE', 'CARTE_EXPIREE',
                            'PLAFOND_DEPASSE', 'OTP_INVALIDE', 'SUSPICION_FRAUDE',
                            'BANQUE_INDISPONIBLE', 'CARTE_INCONNUE', 'CVV_INVALIDE'));
