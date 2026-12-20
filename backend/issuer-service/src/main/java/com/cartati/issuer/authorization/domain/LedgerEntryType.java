package com.cartati.issuer.authorization.domain;

/**
 * Kind of money movement (column ledger_entries.entry_type). The amount is always positive:
 * the direction comes from the type.
 * <ul>
 *   <li>DEBIT: an approved payment (operation_id = transactionId). Written when the money is reserved.</li>
 *   <li>REVERSAL: the payment is cancelled (operation_id = transactionId).</li>
 *   <li>CAPTURE: the payment is paid for good, the balance goes down (operation_id = transactionId, CFL-159).</li>
 *   <li>RELEASE: reserved money never captured, given back: all of it when the reservation expires, or the rest of
 *       a partial capture (operation_id = transactionId, CFL-159).</li>
 *   <li>REFUND: money given back by a merchant (operation_id = refundId).</li>
 *   <li>TOPUP: money added to a prepaid card (operation_id = topups.id, CFL-121).</li>
 *   <li>TOPUP_DEBIT: the same money taken from the current account (same operation_id). Not in the clearing file.</li>
 *   <li>DEPOSIT: cash brought to the counter (operation_id = deposits.id, CFL-156). Not in the clearing file.</li>
 *   <li>CLOSURE_PAYOUT: the balance of a prepaid account paid out when it is closed (operation_id = that account,
 *       CFL-123). CLOSURE_CREDIT: the same money received by a current account (same operation_id). Not in the
 *       clearing file.</li>
 * </ul>
 */
public enum LedgerEntryType {
    DEBIT, REVERSAL, CAPTURE, RELEASE, REFUND, TOPUP, TOPUP_DEBIT, DEPOSIT, CLOSURE_PAYOUT, CLOSURE_CREDIT
}
