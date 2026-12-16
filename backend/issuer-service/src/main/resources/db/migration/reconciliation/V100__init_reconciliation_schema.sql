-- =============================================================================
-- issuer-service · issuer_db · reconciliation module · V100: initial schema
-- Moved from reconciliation-service (recon_db V2, CFL-38) when reconciliation became a module
-- of issuer-service (ADR-0004). Same tables, same constraints, minus processed_events: the
-- authorization module already created that table (V2), with the same columns, and both
-- modules record the events they consumed in it (event ids are UUIDs, they never collide).
-- Source: cartati-platform/docs/database/CARTATI_database_v2.pdf (v2.1), page P7.
--
-- Versions: the authorization module uses V1..V99 (db/migration/authorization), the
-- reconciliation module V100 and up (db/migration/reconciliation), so two people never
-- pick the same number.
--
-- Every evening: clearing.file.ready arrives → one recon run for that business date.
-- The clearing file lines go to clearing_records, the issuer's ledger entries of the
-- day go to issuer_records, both are matched on (operation_id, record_type), and
-- every difference becomes a discrepancy.
--
--   operation_id = transaction_id for a payment, refund_id for a refund
--   record_type  = the clearing file vocabulary, on BOTH sides, so they can be matched:
--                  CAPTURE (money taken from the cardholder: issuer DEBIT not reversed)
--                  REFUND  (money given back: issuer REFUND)
--
-- Rules applied to every table:
--   - ids are UUID; transaction_id / operation_id come from other services: plain
--     columns, never foreign keys to another module's tables
--   - money is BIGINT cents, never FLOAT / DOUBLE, always positive (the direction
--     comes from record_type, as in the clearing file)
--   - created_at TIMESTAMPTZ in UTC
--   - no card number at all: reconciliation does not need it
--
-- Never edit this file once merged: every later change goes in V101__, V102__ ...
-- =============================================================================

-- One reconciliation per business day. run_date UNIQUE: clearing.file.ready may be
-- published again for the same date (same file), it must not start a second run.
CREATE TABLE recon_runs (
    id              UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    run_date        DATE        NOT NULL,
    status          VARCHAR(10) NOT NULL DEFAULT 'RUNNING'
                                CHECK (status IN ('RUNNING', 'COMPLETED', 'FAILED')),
    matched_count   INTEGER     NOT NULL DEFAULT 0 CHECK (matched_count >= 0),
    mismatch_count  INTEGER     NOT NULL DEFAULT 0 CHECK (mismatch_count >= 0),
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_recon_runs_date UNIQUE (run_date)
);

-- The lines of the clearing file of the day (contracts/clearing-file.schema.json).
-- (operationId, type) is unique in the file, so it is unique in a run.
CREATE TABLE clearing_records (
    id              UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    run_id          UUID        NOT NULL REFERENCES recon_runs (id),
    transaction_id  UUID        NOT NULL,             -- the original payment, also for a REFUND
    operation_id    UUID        NOT NULL,
    record_type     VARCHAR(7)  NOT NULL CHECK (record_type IN ('CAPTURE', 'REFUND')),
    amount_cents    BIGINT      NOT NULL CHECK (amount_cents > 0),
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_clearing_records_operation UNIQUE (run_id, operation_id, record_type)
);
CREATE INDEX idx_clearing_records_tx ON clearing_records (transaction_id);

-- The issuer's ledger entries of the same day, read from the authorization module and
-- translated into the clearing vocabulary (see the header). TOPUPs are not in the
-- clearing file and are not stored.
CREATE TABLE issuer_records (
    id              UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    run_id          UUID        NOT NULL REFERENCES recon_runs (id),
    transaction_id  UUID        NOT NULL,
    operation_id    UUID        NOT NULL,
    record_type     VARCHAR(7)  NOT NULL CHECK (record_type IN ('CAPTURE', 'REFUND')),
    amount_cents    BIGINT      NOT NULL CHECK (amount_cents > 0),
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_issuer_records_operation UNIQUE (run_id, operation_id, record_type)
);
CREATE INDEX idx_issuer_records_tx ON issuer_records (transaction_id);

-- The report: one row per operation that does not match.
--   MISSING_AT_CLEARING: the issuer has it, the clearing file does not  → clearing amount NULL
--   MISSING_AT_ISSUER:   the clearing file has it, the issuer does not  → issuer amount NULL
--   AMOUNT_MISMATCH:     both have it with different amounts
-- record_type is kept (not only operation_id): the match is on (operation_id, record_type).
CREATE TABLE discrepancies (
    id                     UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    run_id                 UUID        NOT NULL REFERENCES recon_runs (id),
    transaction_id         UUID        NOT NULL,
    operation_id           UUID        NOT NULL,
    record_type            VARCHAR(7)  NOT NULL CHECK (record_type IN ('CAPTURE', 'REFUND')),
    kind                   VARCHAR(19) NOT NULL
                                       CHECK (kind IN ('MISSING_AT_CLEARING', 'MISSING_AT_ISSUER', 'AMOUNT_MISMATCH')),
    clearing_amount_cents  BIGINT      CHECK (clearing_amount_cents > 0),
    issuer_amount_cents    BIGINT      CHECK (issuer_amount_cents > 0),
    status                 VARCHAR(8)  NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN', 'RESOLVED')),
    created_at             TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_discrepancies_operation UNIQUE (run_id, operation_id, record_type),
    -- the amounts present must match the kind of difference
    CONSTRAINT ck_discrepancies_amounts CHECK (
        (kind = 'MISSING_AT_CLEARING' AND clearing_amount_cents IS NULL AND issuer_amount_cents IS NOT NULL)
     OR (kind = 'MISSING_AT_ISSUER'   AND clearing_amount_cents IS NOT NULL AND issuer_amount_cents IS NULL)
     OR (kind = 'AMOUNT_MISMATCH'     AND clearing_amount_cents IS NOT NULL AND issuer_amount_cents IS NOT NULL
                                      AND clearing_amount_cents <> issuer_amount_cents)
    )
);
CREATE INDEX idx_discrepancies_open ON discrepancies (run_id) WHERE status = 'OPEN';
