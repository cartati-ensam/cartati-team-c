-- CFL-77: the details that the event card.operation.recorded carries and the history screen shows.
-- V2 is merged: never edit it, add columns here.
ALTER TABLE card_transactions
    ADD COLUMN currency            VARCHAR(3)  NOT NULL DEFAULT 'MAD',
    ADD COLUMN merchant_id         VARCHAR(64),         -- NULL for a TOPUP
    ADD COLUMN refusal_code        VARCHAR(32),         -- only when status = REFUSEE
    ADD COLUMN balance_after_cents BIGINT;              -- account balance after the operation, if the issuer sent it
