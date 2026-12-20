/**
 * Reconciliation module of issuer-service (owner: P7 Mouad). Was reconciliation-service until ADR-0004.
 *
 * <p>Every evening the switch publishes {@code clearing.file.ready}. This module loads the clearing file,
 * debits the captured payments (CFL-159), compares each line with the issuer's own operations of the day and
 * records every difference (missing at clearing, missing at issuer, amount mismatch). Tables: recon_runs,
 * clearing_records, issuer_records, discrepancies (migration V100 and up, in db/migration/reconciliation).
 *
 * <p>Rules (checked by ModuleBoundariesTest):
 * <ul>
 *   <li>Same layers as everywhere: domain, dto, repository, service, web, messaging, exception, config.</li>
 *   <li>It reads and settles the issuer's operations only through the authorization module's {@code service}
 *       package, never its repositories, entities or controllers.</li>
 *   <li>No card number at all: only transactionId, operation id, type and amount in cents.</li>
 * </ul>
 */
package com.cartati.issuer.reconciliation;
