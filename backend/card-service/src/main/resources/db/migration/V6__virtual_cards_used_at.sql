-- CFL-128: when a virtual card paid for the first time.
-- Filled by card-service when it consumes card.operation.recorded (AUTHORIZATION / AUTORISEE), never by the
-- card check, which stays read-only. A single-use card with used_at set answers VIRTUAL_ALREADY_USED.
-- Kept even if the payment is later reversed or refunded: once accepted, a single-use card is used for good.

ALTER TABLE virtual_cards ADD COLUMN used_at TIMESTAMPTZ;
