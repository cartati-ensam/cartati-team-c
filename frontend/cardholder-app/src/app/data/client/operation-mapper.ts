import { txReference } from '../../core/format';
import { Operation, OperationFilter, OperationType, RefusalCode, TransactionStatus } from '../../core/models/bank.model';
import type { Page } from './client.api';

/**
 * card-service history (CFL-77): GET /api/cardholders/{id}/operations and GET /api/operations/{operationId}.
 * Turns the backend lines into the app's Operation. A payment and its reversal share the operationId, so the
 * app id is "<operationId>~<type>".
 */
export type BackendOperationType = 'AUTHORIZATION' | 'REVERSAL' | 'REFUND' | 'TOPUP';
export type BackendOperationStatus = 'AUTORISEE' | 'REFUSEE' | 'ANNULEE' | 'REMBOURSEE' | 'CREDITEE';

export interface BackendOperation {
  operationId: string;
  type: BackendOperationType;
  transactionId: string | null;
  cardId: string;
  maskedPan: string;
  status: BackendOperationStatus;
  refusalCode: string | null;
  amountMinor: number;
  currency: string;
  merchantId: string | null;
  balanceAfterMinor: number | null;
  occurredAt: string;
}

export interface BackendPage<T> { content: T[]; page: number; size: number; totalElements: number; totalPages: number }
export interface BackendOperationDetail { operation: BackendOperation; related: BackendOperation[] }

const TYPES: Record<BackendOperationType, OperationType> = {
  AUTHORIZATION: 'PAIEMENT',
  REVERSAL: 'ANNULATION',
  REFUND: 'REMBOURSEMENT',
  TOPUP: 'RECHARGE'
};

/** The app filter → the backend "type" parameter (undefined = all types). */
export const FILTER_TO_TYPE: Record<OperationFilter, BackendOperationType | undefined> = {
  ALL: undefined,
  PAIEMENT: 'AUTHORIZATION',
  ANNULATION: 'REVERSAL',
  REMBOURSEMENT: 'REFUND',
  RECHARGE: 'TOPUP'
};

export function operationId(op: BackendOperation): string {
  return `${op.operationId}~${op.type}`;
}

/** "<operationId>~<type>" → its two parts; a bare id (old link) has no type. */
export function splitOperationId(id: string): { operationId: string; type?: BackendOperationType } {
  const [operationId, type] = id.split('~');
  return { operationId, type: type as BackendOperationType | undefined };
}

/** A top-up is "CREDITEE" in the backend; the app shows credited money as accepted. */
function status(op: BackendOperation): TransactionStatus {
  return op.status === 'CREDITEE' ? 'AUTORISEE' : op.status;
}

/** Negative = money out of the account, positive = money in, 0 = nothing moved (refused or cancelled). */
function signed(op: BackendOperation): number {
  switch (op.type) {
    case 'AUTHORIZATION': return op.status === 'AUTORISEE' ? -op.amountMinor : 0;
    case 'REVERSAL': return 0;
    case 'REFUND':
    case 'TOPUP': return op.amountMinor;
  }
}

function label(op: BackendOperation): string {
  if (op.type === 'TOPUP') return 'Recharge prépayée';
  // the event carries the merchant id only: HttpClientApi replaces it with the shop name (MerchantNames)
  return op.merchantId ?? 'Commerçant';
}

export function toOperation(op: BackendOperation, related: BackendOperation[] = []): Operation {
  const reference = txReference(op.transactionId ?? op.operationId);
  const refunds = related.filter((r) => r.type === 'REFUND').map((r) => ({
    reference: txReference(r.operationId, 'RB'),
    at: r.occurredAt,
    amountMinor: r.amountMinor,
    type: (r.amountMinor >= op.amountMinor ? 'TOTAL' : 'PARTIEL') as 'TOTAL' | 'PARTIEL'
  }));
  return {
    id: operationId(op),
    cardId: op.cardId,
    maskedPan: op.maskedPan,
    transactionId: op.transactionId ?? op.operationId,
    reference,
    type: TYPES[op.type],
    status: status(op),
    refusalCode: (op.refusalCode ?? undefined) as RefusalCode | undefined,
    merchantName: label(op),
    amountMinor: op.amountMinor,
    signedMinor: signed(op),
    balanceAfterMinor: op.balanceAfterMinor ?? undefined,
    at: op.occurredAt,
    refunds: refunds.length ? refunds : undefined
  };
}

export function toOperationPage(page: BackendPage<BackendOperation>): Page<Operation> {
  return {
    content: page.content.map((op) => toOperation(op)),
    totalElements: page.totalElements,
    totalPages: page.totalPages,
    number: page.page,
    size: page.size
  };
}
