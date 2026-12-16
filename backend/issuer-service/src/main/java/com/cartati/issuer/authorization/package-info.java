/**
 * Authorization module of issuer-service (owner: P5 Btissam). Was issuer-auth-service until ADR-0004.
 *
 * <p>Decides each payment for the switch: card check with card-service, limits, balance, holds, OTP,
 * reversals, refunds. Tables: accounts, authorizations, ledger_entries, otp_challenges, daily_spend,
 * topups, card_snapshots, outbox_events (migrations V1 to V99, in db/migration/authorization), plus
 * processed_events, shared with the reconciliation module.
 *
 * <p>Other modules may call its {@code service} package only, never its repositories, entities or
 * controllers (checked by ModuleBoundariesTest). It never depends on the reconciliation module.
 */
package com.cartati.issuer.authorization;
