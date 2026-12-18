-- =============================================================================
-- card-service · card_db · V4: name and phone of the cardholder (CFL-155, CRD-07)
--
-- Why: at the counter the agent finds a client by name, phone or the last 4 digits
-- of a card (GET /api/cardholders?q=). The name and the phone live in users_db
-- (user-service); without a copy here, every search would call user-service.
-- So they are copied once, when the agent creates the cardholder
-- (POST /api/cardholders, right after POST /api/users with the same values).
--
-- A copy: if the phone changes in user-service, this one is not updated.
-- user-service stays the source of truth (login, status); this copy is only for search.
--
-- NULL allowed: cardholders created before this migration have no copy yet.
-- New cardholders always get one (required by the API).
-- Same formats as users_db.users: 100 characters for names, 10 digits for the phone.
--
-- Never edit this file once merged: every later change goes in V5__, V6__ ...
-- =============================================================================

ALTER TABLE card_holders
    ADD COLUMN first_name   VARCHAR(100),
    ADD COLUMN last_name    VARCHAR(100),
    ADD COLUMN phone_number VARCHAR(10);

ALTER TABLE card_holders
    ADD CONSTRAINT chk_card_holders_phone CHECK (phone_number ~ '^[0-9]{10}$');

-- the dashboard lists the newest clients first, and the stats count this month's
CREATE INDEX idx_card_holders_created_at ON card_holders (created_at);
-- cards issued this month, opposed cards
CREATE INDEX idx_cards_created_at ON cards (created_at);
