-- CFL-84 (ISS-06): there is no SMS in CARTATI, the cardholder reads the one-time code in the app
-- (GET /api/issuer/otp/pending). The hash of V2 cannot give the code back, so the code is also kept
-- ENCRYPTED: AES-256-GCM with the key OTP_ENCRYPTION_KEY (environment), never in clear.
-- Value: Base64 of IV (12 bytes) + encrypted code + tag (16 bytes) = 48 characters.
-- Set back to NULL as soon as the payment is decided or the code expired: it never stays longer than needed.
-- code_hash stays: it is still what the typed code is checked against.
ALTER TABLE otp_challenges ADD COLUMN code_encrypted VARCHAR(64);
