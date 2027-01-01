/** Shared values from contracts/common/common.yaml. */
export type TransactionStatus = 'EN_ATTENTE' | 'OTP_REQUIRED' | 'AUTORISEE' | 'REFUSEE' | 'ANNULEE' | 'CAPTUREE' | 'REMBOURSEE';
export type RefusalCode =
  | 'SOLDE_INSUFFISANT' | 'CARTE_BLOQUEE' | 'CARTE_EXPIREE' | 'PLAFOND_DEPASSE' | 'OTP_INVALIDE'
  | 'SUSPICION_FRAUDE' | 'BANQUE_INDISPONIBLE' | 'CVV_INVALIDE' | 'CARTE_INCONNUE';

/** card-service (P6 Soufiane): CardResponse. */
export type ProductType = 'CLASSIC' | 'PREPAID' | 'VIRTUAL';
export type CardStatus = 'ACTIVE' | 'BLOCKED' | 'OPPOSED' | 'CLOSED';

export interface Card {
  id: string;
  holderId: string;
  productType: ProductType;
  maskedPan: string;
  expiryMonth: number;
  expiryYear: number;
  status: CardStatus;
  accountId: string;
  createdAt: string;
  /** Display field, not in CardResponse. */
  holderName?: string;
  /** VIRTUAL: its rules, sent by card-service for virtual cards only. */
  validUntil?: string;
  singleUse?: boolean;
  used?: boolean;
  maxAmountMinor?: number;
  /** VIRTUAL locked to one merchant: the merchant code (merchantId), absent when the card works everywhere. */
  merchantId?: string;
  /** PREPAID: available balance, added by ClientStore from the account (ISS-02), and identification level. */
  balanceMinor?: number;
  maxBalanceMinor?: number;
  kycLevel?: 'ANONYME' | 'VERIFIE';
  /** fraud-service token if this phone added the card to its wallet (CFL-133). */
  walletToken?: string;
}

/** card-service: GET/PUT /api/cards/{id}/limits (+ bounds since CFL-155; usage: ISS-05). */
export interface CardLimits {
  dailyLimitMinor: number;
  monthlyLimitMinor: number;
  bounds?: { dailyMin: number; dailyMax: number; monthlyMin: number; monthlyMax: number };
  usage?: { todayMinor: number; monthMinor: number };
}

/** issuer-service (P5 Btissam): account with balance (ISS-01, ISS-02). */
export interface Account {
  id: string;
  holderId: string;
  type: 'COURANT' | 'PREPAYE';
  number: string;
  balanceMinor: number;
  reservedMinor: number;
  status: 'OUVERT' | 'FERME';
  maxBalanceMinor?: number;
}

/** card-service: cardholder (CardholderResponse + display name). */
export interface Cardholder {
  id: string;
  userId: string;
  firstName: string;
  lastName: string;
  phoneNumber: string;
  createdAt: string;
  status: 'ACTIVE' | 'BLOCKED';
  lockedAt?: string;
  verified?: boolean;
}

export type OperationType = 'PAIEMENT' | 'REMBOURSEMENT' | 'ANNULATION' | 'RECHARGE' | 'DEPOT';

/** One line of the card history (card-service, fed by card.operation.recorded: CRD-02). */
export interface Operation {
  id: string;
  cardId: string;
  maskedPan: string;
  transactionId: string;
  reference: string;
  type: OperationType;
  status: TransactionStatus;
  refusalCode?: RefusalCode;
  merchantName: string;
  amountMinor: number;
  /** Signed: negative debit, positive credit, 0 if no money moved. */
  signedMinor: number;
  balanceAfterMinor?: number;
  authorizationCode?: string;
  channel?: 'ECOMMERCE' | 'TERMINAL' | 'WALLET_QR';
  at: string;
  /** Refunds linked to a payment. */
  refunds?: { reference: string; at: string; amountMinor: number; type: 'TOTAL' | 'PARTIEL' }[];
}

/** Pending 3-D Secure challenge shown in C-07 (ISS-06). */
export interface OtpChallenge {
  transactionId: string;
  code: string;
  merchantName: string;
  amountMinor: number;
  maskedPan: string;
  expiresAt: string;
}

/** C-08: virtual card request (CRD-03). */
export interface VirtualCardRequest {
  /** The holder's physical card the virtual card is attached to (it debits the same account). */
  parentCardId: string;
  validity: 'ONCE' | 'H1' | 'H6' | 'H24';
  maxAmountMinor: number;
  /** Merchant code (card-service pattern [A-Za-z0-9_-]{1,64}): the card is refused anywhere else. */
  merchantId?: string;
}

/** C-09: the ONLY time a full PAN and CVV reach the app. */
/** CFL-167: whether the holder has an e-code yet, and whether it is locked (5 wrong tries). */
export interface ECodeStatus {
  set: boolean;
  locked: boolean;
}

/**
 * CFL-167: the full details of one of the holder's cards, after his e-code (card-service POST /api/cards/{id}/details).
 * cvv is null (cvvAvailable false) only when card-service cannot find it again.
 */
export interface CardDetails {
  cardId: string;
  pan: string;
  expiry: string;
  cvv: string | null;
  cvvAvailable: boolean;
  holderName?: string | null;
}

export interface VirtualCardReveal {
  card: Card;
  pan: string;
  cvv: string;
  expiry: string;
}

/** C-11b: one-time QR payload, CTI2.<token>.<nonce>.<cryptogram> (CFL-133). */
export interface WalletQr {
  payload: string;
  expiresAt: string;
}

export type OperationFilter = 'ALL' | 'PAIEMENT' | 'REMBOURSEMENT' | 'RECHARGE' | 'ANNULATION';

export const STATUS_META: Record<TransactionStatus, { label: string; badge: string }> = {
  EN_ATTENTE: { label: 'En attente', badge: 'b-att' },
  OTP_REQUIRED: { label: 'Code requis', badge: 'b-otp' },
  AUTORISEE: { label: 'Autorisée', badge: 'b-aut' },
  REFUSEE: { label: 'Refusée', badge: 'b-ref' },
  ANNULEE: { label: 'Annulée', badge: 'b-ann' },
  CAPTUREE: { label: 'Encaissée', badge: 'b-cap' },
  REMBOURSEE: { label: 'Remboursée', badge: 'b-rem' }
};

export const CARD_STATUS_META: Record<CardStatus | 'EXPIRED', { label: string; badge: string; cls: string }> = {
  ACTIVE: { label: 'Active', badge: 'b-card-act', cls: '' },
  BLOCKED: { label: 'Bloquée', badge: 'b-card-blo', cls: 'st-blo' },
  OPPOSED: { label: 'En opposition', badge: 'b-card-opp', cls: 'st-opp' },
  CLOSED: { label: 'Clôturée', badge: 'b-card-clo', cls: 'st-clo' },
  EXPIRED: { label: 'Expirée', badge: 'b-card-exp', cls: 'st-exp' }
};

export const PRODUCT_META: Record<ProductType, { label: string; cls: string }> = {
  CLASSIC: { label: 'Classique', cls: 'cv-classic' },
  PREPAID: { label: 'Prépayée', cls: 'cv-prepaid' },
  VIRTUAL: { label: 'Virtuelle', cls: 'cv-virtual' }
};

export function refusalMessage(code?: RefusalCode): string {
  switch (code) {
    case 'SOLDE_INSUFFISANT': return 'Solde insuffisant';
    case 'CARTE_BLOQUEE': return 'Carte bloquée';
    case 'CARTE_EXPIREE': return 'Carte expirée';
    case 'PLAFOND_DEPASSE': return 'Plafond dépassé';
    case 'OTP_INVALIDE': return 'Code invalide';
    case 'SUSPICION_FRAUDE': return 'Suspicion de fraude';
    case 'BANQUE_INDISPONIBLE': return 'Banque indisponible';
    case 'CVV_INVALIDE': return 'CVV invalide';
    case 'CARTE_INCONNUE': return 'Carte inconnue';
    default: return 'Refusée';
  }
}

/** Expired = past its expiry month, or a virtual card past validUntil / already used once. */
export function effectiveStatus(c: Card, now = new Date()): CardStatus | 'EXPIRED' {
  if (c.status !== 'ACTIVE') {
    return c.status;
  }
  if (c.productType === 'VIRTUAL' && ((c.validUntil && new Date(c.validUntil) < now) || (c.singleUse && c.used))) {
    return 'EXPIRED';
  }
  const endOfMonth = new Date(c.expiryYear, c.expiryMonth, 1);
  return endOfMonth <= now ? 'EXPIRED' : 'ACTIVE';
}

/** "497010******1234" -> "4970 10•• •••• 1234" (card face). */
export function panFace(masked: string): string {
  const d = masked.replace(/\*/g, '•');
  return d.replace(/(.{4})(?=.)/g, '$1 ');
}

export function lastFour(masked: string): string {
  return masked.slice(-4);
}
