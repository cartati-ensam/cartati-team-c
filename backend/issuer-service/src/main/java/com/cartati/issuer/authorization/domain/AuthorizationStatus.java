package com.cartati.issuer.authorization.domain;

/**
 * Status of an authorization in issuer_db (column authorizations.status).
 * Same values as contracts/common/common.yaml (TransactionStatus) for what the issuer can answer.
 * <ul>
 *   <li>OTP_REQUIRED: online payment waiting for the one-time code (CFL-81).</li>
 *   <li>AUTORISEE: approved, an authorization code was given. Also once captured (CFL-159): see the ledger.</li>
 *   <li>REFUSEE: refused, always with a {@link RefusalCode}.</li>
 *   <li>ANNULEE: reversed, never captured in time (CFL-159), or a reversal that arrived before its authorization.</li>
 * </ul>
 */
public enum AuthorizationStatus {
    OTP_REQUIRED, AUTORISEE, REFUSEE, ANNULEE
}
