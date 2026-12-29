-- CFL-167: the holder sees the full details of his own card (number, expiry, CVV) after typing his e-code.

-- One e-code per cardholder: a BCrypt hash only, never the code itself.
-- 5 wrong tries lock it (locked_at); an AGENT or ADMIN resets it by deleting the row, the holder then sets a new one.
CREATE TABLE holder_ecodes (
    holder_id        UUID         PRIMARY KEY REFERENCES card_holders (id),
    code_hash        VARCHAR(100) NOT NULL CHECK (code_hash LIKE '$2%'),   -- BCrypt
    failed_attempts  INTEGER      NOT NULL DEFAULT 0 CHECK (failed_attempts >= 0),
    locked_at        TIMESTAMPTZ,
    created_at       TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at       TIMESTAMPTZ  NOT NULL DEFAULT now()
);

-- Every time the full details of a card were shown: which card, to whom, when. Never updated, only inserted.
CREATE TABLE card_detail_views (
    id         UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    card_id    UUID        NOT NULL REFERENCES cards (id),
    viewed_by  UUID        NOT NULL,                     -- users.id of the holder (reference, no FK)
    viewed_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_card_detail_views_card ON card_detail_views (card_id, viewed_at);
