-- CFL-126: temporary virtual cards.
--
-- 1. idempotency_key: the Idempotency-Key header of POST /api/cards/virtual. A double tap sends the same
--    key twice: the UNIQUE constraint guarantees ONE card, and the second call gets that card back.
--    NOT NULL is safe: no virtual card was created before this migration (no code inserted any).
-- 2. idx_virtual_cards_valid_until: the expiry job looks for the cards whose validity is over.

ALTER TABLE virtual_cards ADD COLUMN idempotency_key UUID NOT NULL;
ALTER TABLE virtual_cards ADD CONSTRAINT uq_virtual_cards_idempotency_key UNIQUE (idempotency_key);

CREATE INDEX idx_virtual_cards_valid_until ON virtual_cards (valid_until);
