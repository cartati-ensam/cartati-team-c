import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable, catchError, forkJoin, from, map, of, switchMap, throwError } from 'rxjs';
import { environment } from '../../../environments/environment';
import { AuthService } from '../../core/auth/auth.service';
import { formatAmount, uuid } from '../../core/format';
import { UserProfile } from '../../core/models/auth.model';
import {
  Account, Card, CardDetails, CardLimits, Cardholder, ECodeStatus, Operation, OperationFilter, OtpChallenge, VirtualCardRequest,
  VirtualCardReveal, WalletQr
} from '../../core/models/bank.model';
import { BackendAccount, BackendCardholder, toAccount, toCardholder } from './account-mapper';
import { MerchantNames } from './merchant-names';
import { WALLET_QR_PREFIX, WalletKeys, cryptogram, newDeviceId } from './wallet-keys';
import {
  BackendOperation, BackendOperationDetail, BackendPage, FILTER_TO_TYPE, splitOperationId, toOperation, toOperationPage
} from './operation-mapper';
import { HOUR, MockBank } from '../mock-bank';
import { mockDelay, mockError } from '../mock-delay';

export interface Page<T> { content: T[]; totalElements: number; totalPages: number; number: number; size: number }
export interface OperationQuery { type: OperationFilter; cardId?: string; page: number; size: number }
/** issuer-service TopUpResponse (CFL-121), amounts in cents. */
/** issuer-service PendingOtpResponse (CFL-84): merchantId only, the issuer never receives the merchant's name. */
interface PendingOtpResponse {
  transactionId: string; code: string; amountMinor: number; currency: string; merchantId: string; maskedPan: string; expiresAt: string;
}
/** issuer-service CardUsageResponse (CFL-156). */
interface CardUsageResponse { cardId: string; spentTodayMinor: number; spentThisMonthMinor: number }
/** card-service WalletResponse (CFL-133). */
interface WalletResponse { cardId: string; maskedPan: string; token: string; expiresAt: string }

export interface TopupResult {
  topupId: string;
  cardId: string;
  amountMinor: number;
  /** The new balance of the prepaid account. */
  prepaidBalanceMinor: number;
  /** What can still be spent on the source account (balance − hold). */
  sourceAvailableMinor: number;
}

/**
 * C-08 choice → card-service rules (CFL-126). "Usage unique" still needs a validity: 24 h, the longest allowed.
 */
export const VIRTUAL_VALIDITY: Record<VirtualCardRequest['validity'], { singleUse: boolean; validityHours: number }> = {
  ONCE: { singleUse: true, validityHours: 24 },
  H1: { singleUse: false, validityHours: 1 },
  H6: { singleUse: false, validityHours: 6 },
  H24: { singleUse: false, validityHours: 24 }
};

/** card-service VirtualCardResponse (CFL-126): pan and cvv only on the first call (201), never on a replay (200). */
interface VirtualCardResponse {
  card: Card;
  rules: { parentCardId: string; singleUse: boolean; maxAmountMinor: number; merchantId?: string; validUntil: string };
  pan?: string;
  cvv?: string;
}

/** "dd/MM HH:mm", local time: the end of validity shown on the reveal screen. */
export function validityText(iso: string): string {
  const d = new Date(iso);
  const pad = (n: number) => n.toString().padStart(2, '0');
  return `${pad(d.getDate())}/${pad(d.getMonth() + 1)} ${pad(d.getHours())}:${pad(d.getMinutes())}`;
}

/**
 * The bounds of card-service application.yml (min-/max-daily-minor, min-/max-monthly-minor). Used by the mock, and
 * in HTTP mode only if a response has no bounds: card-service sends them since CFL-155.
 */
export const DEFAULT_BOUNDS = { dailyMin: 10000, dailyMax: 5000000, monthlyMin: 10000, monthlyMax: 20000000 };

/** card-service CardLimitsResponse (CFL-155): the bounds use the backend names, all in cents. */
interface CardLimitsResponse {
  cardId: string;
  dailyLimitMinor: number;
  monthlyLimitMinor: number;
  bounds?: { dailyMinMinor: number; dailyMaxMinor: number; monthlyMinMinor: number; monthlyMaxMinor: number };
}

function toCardLimits(l: CardLimitsResponse): CardLimits {
  const b = l.bounds;
  return { dailyLimitMinor: l.dailyLimitMinor, monthlyLimitMinor: l.monthlyLimitMinor,
    bounds: b ? { dailyMin: b.dailyMinMinor, dailyMax: b.dailyMaxMinor, monthlyMin: b.monthlyMinMinor, monthlyMax: b.monthlyMaxMinor }
      : DEFAULT_BOUNDS };
}

/**
 * Cardholder space (role CLIENT).
 * card-service (P6 Soufiane): cards, limits, history, virtual cards, wallet.
 * issuer-service (P5 Btissam): balances, prepaid top-up, pending OTP.
 */
export abstract class ClientApi {
  abstract me(): Observable<Cardholder>;
  abstract accounts(holderId: string): Observable<Account[]>;
  abstract cards(holderId: string): Observable<Card[]>;
  abstract card(cardId: string): Observable<Card>;
  abstract block(cardId: string): Observable<Card>;
  abstract unblock(cardId: string): Observable<Card>;
  abstract oppose(cardId: string, reason: string): Observable<Card>;
  abstract limits(cardId: string): Observable<CardLimits>;
  abstract updateLimits(cardId: string, dailyLimitMinor: number, monthlyLimitMinor: number): Observable<CardLimits>;
  abstract operations(holderId: string, query: OperationQuery): Observable<Page<Operation>>;
  abstract operation(operationId: string): Observable<Operation>;
  abstract pendingOtp(): Observable<OtpChallenge | null>;
  /** idempotencyKey: a UUID made once per form, so a retry after a network error cannot create a second card. */
  abstract createVirtual(holderId: string, request: VirtualCardRequest, idempotencyKey: string): Observable<VirtualCardReveal>;
  /** idempotencyKey: a UUID made once per form, so a retry cannot debit the source account twice. */
  abstract topup(cardId: string, amountMinor: number, sourceAccountId: string, idempotencyKey: string): Observable<TopupResult>;
  abstract addToWallet(cardId: string): Observable<Card>;
  abstract removeFromWallet(cardId: string): Observable<Card>;
  abstract walletQr(cardId: string): Observable<WalletQr>;
  /** CFL-167: whether the holder has chosen his e-code, and whether it is locked. */
  abstract ecodeStatus(): Observable<ECodeStatus>;
  /** CFL-167: the holder chooses his e-code (6 digits), once. */
  abstract createEcode(code: string): Observable<void>;
  /** CFL-167: the card's full details after the right e-code. 422 ECODE_INVALID, 423 ECODE_LOCKED, 409 ECODE_NOT_SET. */
  abstract cardDetails(cardId: string, code: string): Observable<CardDetails>;
}

@Injectable()
export class HttpClientApi extends ClientApi {
  private readonly http = inject(HttpClient);
  private readonly walletKeys = inject(WalletKeys);
  private readonly merchants = inject(MerchantNames);
  private readonly base = `${environment.gatewayBaseUrl}/api`;

  /** card-service does not say which cards are in a wallet: this phone knows the ones it added (CFL-133). */
  private readonly withWallet = (card: Card): Card => {
    const entry = this.walletKeys.get(card.id);
    return entry && card.status !== 'OPPOSED' && card.status !== 'CLOSED' ? { ...card, walletToken: entry.token } : { ...card, walletToken: undefined };
  };

  /**
   * Exists (CFL-76): GET /api/cardholders/me (card-service, from X-User-Id) + GET /api/users/me (user-service:
   * name, phone, status). card-service keeps only the user_id, never the person's details.
   */
  me(): Observable<Cardholder> {
    return forkJoin({
      holder: this.http.get<BackendCardholder>(`${this.base}/cardholders/me`),
      user: this.http.get<UserProfile>(`${this.base}/users/me`)
    }).pipe(map(({ holder, user }) => toCardholder(holder, user)));
  }

  /**
   * Accounts of a holder = the accounts of their cards: GET /api/cardholders/{id}/cards gives each card's accountId,
   * then GET /api/issuer/accounts/{accountId} gives its balance.
   * TODO(MISSING-ENDPOINT: ISS-02) the issuer URL is the one PROPOSED to P5 Btissam (MISSING-ENDPOINTS.md):
   * until issuer-service exposes it, this call fails with 404 and the screens show the error.
   */
  accounts(holderId: string): Observable<Account[]> {
    return this.cards(holderId).pipe(
      switchMap((cards) => {
        const ids = [...new Set(cards.map((c) => c.accountId))];
        if (!ids.length) return of([] as Account[]);
        return forkJoin(ids.map((id) => this.http.get<BackendAccount>(`${this.base}/issuer/accounts/${id}`)))
          .pipe(map((accounts) => accounts.map((a) => toAccount(a, holderId))));
      })
    );
  }

  /** Exists: GET /api/cardholders/{id}/cards */
  cards(holderId: string): Observable<Card[]> {
    return this.http.get<Card[]>(`${this.base}/cardholders/${holderId}/cards`).pipe(map((cards) => cards.map(this.withWallet)));
  }

  /** Exists: GET /api/cards/{id} */
  card(cardId: string): Observable<Card> {
    return this.http.get<Card>(`${this.base}/cards/${cardId}`).pipe(map(this.withWallet));
  }

  /** Exists: POST /api/cards/{id}/block */
  block(cardId: string): Observable<Card> {
    return this.http.post<Card>(`${this.base}/cards/${cardId}/block`, { reason: 'Blocage par le porteur' }).pipe(map(this.withWallet));
  }

  /** Exists: POST /api/cards/{id}/unblock */
  unblock(cardId: string): Observable<Card> {
    return this.http.post<Card>(`${this.base}/cards/${cardId}/unblock`, { reason: 'Déblocage par le porteur' }).pipe(map(this.withWallet));
  }

  /** Exists: POST /api/cards/{id}/oppose (final) */
  oppose(cardId: string, reason: string): Observable<Card> {
    this.walletKeys.remove(cardId);   // card-service revokes the token of an opposed card (CFL-133)
    return this.http.post<Card>(`${this.base}/cards/${cardId}/oppose`, { reason }).pipe(map(this.withWallet));
  }

  /**
   * Exists: GET /api/cards/{id}/limits (card-service, bounds since CFL-155) and GET /api/issuer/cards/{id}/usage
   * (issuer-service, CFL-156: spent today / this month). The usage is optional: if the issuer does not know the
   * card yet (a card just created), the limits still show, without the usage bars.
   */
  limits(cardId: string): Observable<CardLimits> {
    return forkJoin({
      limits: this.http.get<CardLimitsResponse>(`${this.base}/cards/${cardId}/limits`).pipe(map(toCardLimits)),
      usage: this.http.get<CardUsageResponse>(`${this.base}/issuer/cards/${cardId}/usage`).pipe(catchError(() => of(null)))
    }).pipe(map(({ limits, usage }) => usage
      ? { ...limits, usage: { todayMinor: usage.spentTodayMinor, monthMinor: usage.spentThisMonthMinor } }
      : limits));
  }

  /** Exists: PUT /api/cards/{id}/limits. Outside the bounds: 400 VALIDATION_ERROR; daily above monthly: 400 LIMITS_INVALID. */
  updateLimits(cardId: string, dailyLimitMinor: number, monthlyLimitMinor: number): Observable<CardLimits> {
    return this.http.put<CardLimitsResponse>(`${this.base}/cards/${cardId}/limits`, { dailyLimitMinor, monthlyLimitMinor })
      .pipe(map(toCardLimits));
  }

  /** Exists (CFL-77): GET /api/cardholders/{id}/operations, fed by card.operation.recorded. Owner only. */
  operations(holderId: string, query: OperationQuery): Observable<Page<Operation>> {
    let params = new HttpParams().set('page', query.page).set('size', query.size);
    const type = FILTER_TO_TYPE[query.type];
    if (type) params = params.set('type', type);
    if (query.cardId) params = params.set('cardId', query.cardId);
    return this.http.get<BackendPage<BackendOperation>>(`${this.base}/cardholders/${holderId}/operations`, { params })
      .pipe(map(toOperationPage), switchMap((p) => this.merchants.fill(p.content).pipe(map((content) => ({ ...p, content })))));
  }

  /** Exists (CFL-77): GET /api/operations/{operationId}?type=, with the other lines of the same payment. */
  operation(id: string): Observable<Operation> {
    const { operationId, type } = splitOperationId(id);
    const params = type ? new HttpParams().set('type', type) : undefined;
    return this.http.get<BackendOperationDetail>(`${this.base}/operations/${operationId}`, { params })
      .pipe(map((d) => toOperation(d.operation, d.related)), switchMap((op) => this.merchants.fill([op])), map(([op]) => op));
  }

  /**
   * Exists (CFL-84): GET /api/issuer/otp/pending. 200 = the newest code waiting for this holder, 204 = nothing
   * pending. The issuer only knows the merchant's id: the shop name comes from acquirer-service, like in the history.
   */
  pendingOtp(): Observable<OtpChallenge | null> {
    return this.http.get<PendingOtpResponse>(`${this.base}/issuer/otp/pending`, { observe: 'response' })
      .pipe(map((res) => res.status === 204 || !res.body ? null : {
        transactionId: res.body.transactionId,
        code: res.body.code,
        merchantName: res.body.merchantId,
        amountMinor: res.body.amountMinor,
        maskedPan: res.body.maskedPan,
        expiresAt: res.body.expiresAt
      }), switchMap((otp) => otp ? this.merchants.fill([otp]).pipe(map(([o]) => o)) : of(null)));
  }

  /**
   * Exists (CFL-126): POST /api/cards/virtual. 201 with the full number and CVV, the only time they are sent.
   * 200 = this Idempotency-Key already made a card: same card, no number, so there is nothing to reveal.
   */
  createVirtual(_holderId: string, request: VirtualCardRequest, idempotencyKey: string): Observable<VirtualCardReveal> {
    const body = { parentCardId: request.parentCardId, ...VIRTUAL_VALIDITY[request.validity], maxAmountMinor: request.maxAmountMinor,
      merchantId: request.merchantId || null };
    return this.http.post<VirtualCardResponse>(`${this.base}/cards/virtual`, body, { headers: { 'Idempotency-Key': idempotencyKey } }).pipe(
      map((r) => {
        if (!r.pan || !r.cvv) {
          throw new Error('Cette carte virtuelle a déjà été créée : son numéro ne peut plus être affiché.');
        }
        const card: Card = { ...r.card, validUntil: r.rules.validUntil, singleUse: r.rules.singleUse, used: false,
          maxAmountMinor: r.rules.maxAmountMinor, merchantId: r.rules.merchantId };
        return { card, pan: r.pan, cvv: r.cvv, expiry: validityText(r.rules.validUntil) };
      })
    );
  }

  /** Exists (CFL-121, issuer-service P5 Btissam): POST /api/issuer/prepaid/{cardId}/topup, from a current account. */
  topup(cardId: string, amountMinor: number, sourceAccountId: string, idempotencyKey: string): Observable<TopupResult> {
    return this.http.post<TopupResult>(`${this.base}/issuer/prepaid/${cardId}/topup`, { sourceAccountId, amountMinor, currency: 'MAD' },
      { headers: { 'Idempotency-Key': idempotencyKey } });
  }

  /**
   * Exists (CFL-133): POST /api/cards/{id}/wallet. The phone makes a random deviceId (the cryptogram key), card-service
   * asks fraud-service for a token. Both stay on this phone only; the card number never comes here.
   */
  addToWallet(cardId: string): Observable<Card> {
    const deviceId = newDeviceId();
    return this.http.post<WalletResponse>(`${this.base}/cards/${cardId}/wallet`, { deviceId }).pipe(
      switchMap((r) => {
        this.walletKeys.put(cardId, { token: r.token, deviceId, expiresAt: r.expiresAt });
        return this.card(cardId);
      })
    );
  }

  /** Exists (CFL-133): DELETE /api/cards/{id}/wallet, the token is revoked. The local keys go too. */
  removeFromWallet(cardId: string): Observable<Card> {
    return this.http.delete<void>(`${this.base}/cards/${cardId}/wallet`).pipe(
      switchMap(() => {
        this.walletKeys.remove(cardId);
        return this.card(cardId);
      })
    );
  }

  /** Exists (CFL-167): GET /api/cardholders/me/ecode. */
  ecodeStatus(): Observable<ECodeStatus> {
    return this.http.get<ECodeStatus>(`${this.base}/cardholders/me/ecode`);
  }

  /** Exists (CFL-167): PUT /api/cardholders/me/ecode, 204. card-service keeps a BCrypt hash only. */
  createEcode(code: string): Observable<void> {
    return this.http.put<void>(`${this.base}/cardholders/me/ecode`, { code });
  }

  /**
   * Exists (CFL-167): POST /api/cards/{id}/details. A POST so the e-code stays out of URLs; card-service answers
   * with Cache-Control: no-store. The answer is never stored by the app: the screen drops it when hidden.
   */
  cardDetails(cardId: string, code: string): Observable<CardDetails> {
    return this.http.post<CardDetails>(`${this.base}/cards/${cardId}/details`, { code });
  }

  /**
   * Built on the phone, no call: a new nonce and its cryptogram, read by the merchant terminal (CFL-134), checked once by
   * fraud-service (CFL-132). The 60 s countdown is for the screen: fraud-service only refuses a nonce used twice.
   */
  walletQr(cardId: string): Observable<WalletQr> {
    const entry = this.walletKeys.get(cardId);
    if (!entry) {
      return throwError(() => new Error('Cette carte n\'est pas dans le portefeuille de cet appareil. Ajoutez-la depuis le détail de la carte.'));
    }
    const nonce = uuid();
    return from(cryptogram(entry.deviceId, entry.token, nonce)).pipe(
      map((c) => ({ payload: `${WALLET_QR_PREFIX}.${entry.token}.${nonce}.${c}`, expiresAt: new Date(Date.now() + 60000).toISOString() }))
    );
  }
}

@Injectable()
export class MockClientApi extends ClientApi {
  private readonly bank = inject(MockBank);
  private readonly auth = inject(AuthService);

  me(): Observable<Cardholder> {
    const userId = this.auth.session()?.userId;
    const holder = userId ? this.bank.holderOfUser(userId) : undefined;
    return holder ? mockDelay(holder, 350) : mockError(404, 'NOT_FOUND', 'Aucun porteur lié à cet utilisateur.');
  }

  accounts(holderId: string): Observable<Account[]> {
    return mockDelay(this.bank.accountsOf(holderId), 400);
  }

  cards(holderId: string): Observable<Card[]> {
    return mockDelay(this.bank.cardsOf(holderId), 450);
  }

  card(cardId: string): Observable<Card> {
    const card = this.bank.card(cardId);
    return card ? mockDelay(card, 350) : mockError(404, 'NOT_FOUND', 'Carte introuvable.');
  }

  block(cardId: string): Observable<Card> {
    return this.changeStatus(cardId, 'BLOCKED');
  }

  unblock(cardId: string): Observable<Card> {
    return this.changeStatus(cardId, 'ACTIVE');
  }

  oppose(cardId: string): Observable<Card> {
    return this.changeStatus(cardId, 'OPPOSED');
  }

  limits(cardId: string): Observable<CardLimits> {
    const l = this.bank.limits.get(cardId);
    return l ? mockDelay({ ...l, bounds: DEFAULT_BOUNDS }, 350) : mockError(404, 'NOT_FOUND', 'Carte introuvable.');
  }

  updateLimits(cardId: string, dailyLimitMinor: number, monthlyLimitMinor: number): Observable<CardLimits> {
    const l = this.bank.limits.get(cardId);
    const b = DEFAULT_BOUNDS;
    if (!l) {
      return mockError(404, 'NOT_FOUND', 'Carte introuvable.');
    }
    if (dailyLimitMinor < b.dailyMin || dailyLimitMinor > b.dailyMax || monthlyLimitMinor < b.monthlyMin || monthlyLimitMinor > b.monthlyMax) {
      return mockError(400, 'VALIDATION_ERROR', 'Plafond hors des limites autorisées par la banque.', 600);
    }
    if (dailyLimitMinor > monthlyLimitMinor) {
      return mockError(400, 'VALIDATION_ERROR', 'Le plafond journalier ne peut pas dépasser le plafond mensuel.', 600);
    }
    Object.assign(l, { dailyLimitMinor, monthlyLimitMinor });
    return mockDelay({ ...l, bounds: b }, 700);
  }

  operations(holderId: string, query: OperationQuery): Observable<Page<Operation>> {
    const cardIds = new Set(this.bank.cardsOf(holderId).map((c) => c.id));
    const types: Record<OperationFilter, string[]> = {
      ALL: [], PAIEMENT: ['PAIEMENT'], REMBOURSEMENT: ['REMBOURSEMENT'], RECHARGE: ['RECHARGE', 'DEPOT'], ANNULATION: ['ANNULATION']
    };
    const all = this.bank.operations.filter((o) => cardIds.has(o.cardId) && (!query.cardId || o.cardId === query.cardId)
      && (query.type === 'ALL' || types[query.type].includes(o.type)));
    const start = query.page * query.size;
    return mockDelay({ content: all.slice(start, start + query.size), totalElements: all.length,
      totalPages: Math.max(1, Math.ceil(all.length / query.size)), number: query.page, size: query.size }, 600);
  }

  operation(operationId: string): Observable<Operation> {
    const op = this.bank.operations.find((o) => o.id === operationId);
    return op ? mockDelay(op, 350) : mockError(404, 'NOT_FOUND', 'Opération introuvable.');
  }

  pendingOtp(): Observable<OtpChallenge | null> {
    // The pending challenge of the demo: the TechStore payment waiting for its code (the merchant-web demo terminal accepts 123456).
    const pending = this.bank.operations.find((o) => o.status === 'EN_ATTENTE' || o.status === 'OTP_REQUIRED');
    if (!pending) {
      return mockDelay(null, 300);
    }
    if (Date.now() - this.bank.otpCreatedAt > 170000) {
      this.bank.otpCreatedAt = Date.now();
    }
    return mockDelay<OtpChallenge>({
      transactionId: pending.transactionId, code: this.bank.otpCode, merchantName: pending.merchantName,
      amountMinor: pending.amountMinor, maskedPan: pending.maskedPan, expiresAt: new Date(this.bank.otpCreatedAt + 180000).toISOString()
    }, 400);
  }

  createVirtual(holderId: string, request: VirtualCardRequest, _idempotencyKey: string): Observable<VirtualCardReveal> {
    const courant = this.bank.accountsOf(holderId).find((a) => a.type === 'COURANT');
    if (!courant) {
      return mockError(409, 'INVALID_STATUS_TRANSITION', 'Aucun compte courant pour adosser la carte virtuelle.');
    }
    if (request.maxAmountMinor <= 0 || request.maxAmountMinor > courant.balanceMinor - courant.reservedMinor) {
      return mockError(400, 'VALIDATION_ERROR', `Montant maximum invalide (disponible : ${formatAmount(courant.balanceMinor - courant.reservedMinor)} MAD).`, 700);
    }
    if (request.merchantId && !/^[A-Za-z0-9_-]{1,64}$/.test(request.merchantId)) {
      return mockError(400, 'VALIDATION_ERROR', 'Code commerçant invalide (lettres, chiffres, - et _).', 700);
    }
    const { singleUse, validityHours } = VIRTUAL_VALIDITY[request.validity];
    const validUntil = new Date(Date.now() + validityHours * HOUR);
    const { pan, masked } = this.bank.newPan();
    const holder = this.bank.holder(holderId);
    const card: Card = {
      id: this.bank.nextId('ca4d2000'), holderId, productType: 'VIRTUAL', maskedPan: masked, expiryMonth: validUntil.getMonth() + 1,
      expiryYear: validUntil.getFullYear(), status: 'ACTIVE', accountId: courant.id, createdAt: new Date().toISOString(),
      holderName: holder ? `${holder.firstName} ${holder.lastName}` : undefined, validUntil: validUntil.toISOString(),
      singleUse, used: false, maxAmountMinor: request.maxAmountMinor, merchantId: request.merchantId
    };
    this.bank.cards.push(card);
    this.bank.limits.set(card.id, { dailyLimitMinor: request.maxAmountMinor, monthlyLimitMinor: request.maxAmountMinor, usage: { todayMinor: 0, monthMinor: 0 } });
    const cvv = String(100 + Math.floor(Math.random() * 900));
    return mockDelay<VirtualCardReveal>({ card, pan, cvv, expiry: validityText(validUntil.toISOString()) }, 1100);
  }

  topup(cardId: string, amountMinor: number, sourceAccountId: string, idempotencyKey: string): Observable<TopupResult> {
    const card = this.bank.card(cardId);
    const prepaidAcc = card ? this.bank.accounts.find((a) => a.id === card.accountId) : undefined;
    const source = this.bank.accounts.find((a) => a.id === sourceAccountId);
    if (!card || card.productType !== 'PREPAID' || !prepaidAcc || !source) {
      return mockError(404, 'NOT_FOUND', 'Carte prépayée ou compte source introuvable.');
    }
    if (card.status !== 'ACTIVE') {
      return mockError(409, 'INVALID_STATUS_TRANSITION', 'Carte bloquée ou en opposition : recharge impossible.');
    }
    const max = prepaidAcc.maxBalanceMinor ?? 500000;
    if (amountMinor <= 0 || prepaidAcc.balanceMinor + amountMinor > max) {
      return mockError(422, 'MAX_BALANCE_EXCEEDED', `Le solde dépasserait le maximum autorisé (${formatAmount(max)} MAD).`, 700);
    }
    if (source.balanceMinor - source.reservedMinor < amountMinor) {
      return mockError(422, 'INSUFFICIENT_FUNDS', 'Solde insuffisant sur le compte source.', 700);
    }
    source.balanceMinor -= amountMinor;
    prepaidAcc.balanceMinor += amountMinor;
    card.balanceMinor = prepaidAcc.balanceMinor;
    this.bank.addOperation({ cardId, maskedPan: card.maskedPan, transactionId: idempotencyKey, type: 'RECHARGE', status: 'AUTORISEE', merchantName: 'Recharge prépayée',
      amountMinor, signedMinor: amountMinor, balanceAfterMinor: prepaidAcc.balanceMinor, at: new Date().toISOString() });
    return mockDelay<TopupResult>({ topupId: idempotencyKey, cardId, amountMinor, prepaidBalanceMinor: prepaidAcc.balanceMinor,
      sourceAvailableMinor: source.balanceMinor - source.reservedMinor }, 900);
  }

  addToWallet(cardId: string): Observable<Card> {
    const card = this.bank.card(cardId);
    if (!card) {
      return mockError(404, 'NOT_FOUND', 'Carte introuvable.');
    }
    if (card.status !== 'ACTIVE' || card.productType === 'VIRTUAL') {
      return mockError(409, 'CARD_NOT_ACTIVE', 'Seule une carte physique active peut être ajoutée au portefeuille.');
    }
    card.walletToken = card.walletToken ?? newDeviceId();   // same shape as a fraud-service token: 43 base64url characters
    return mockDelay(card, 800);
  }

  removeFromWallet(cardId: string): Observable<Card> {
    const card = this.bank.card(cardId);
    if (!card) {
      return mockError(404, 'NOT_FOUND', 'Carte introuvable.');
    }
    card.walletToken = undefined;
    return mockDelay(card, 600);
  }

  /** CFL-167 mock: the e-code lives in memory for the session, like card-service's hash; 5 wrong tries lock it. */
  private ecode: { code: string; failures: number } | null = null;

  ecodeStatus(): Observable<ECodeStatus> {
    return mockDelay({ set: this.ecode !== null, locked: (this.ecode?.failures ?? 0) >= 5 }, 300);
  }

  createEcode(code: string): Observable<void> {
    if (!/^[0-9]{6}$/.test(code)) {
      return mockError(400, 'VALIDATION_ERROR', 'L\'e-code doit contenir 6 chiffres');
    }
    if (this.ecode) {
      return mockError(409, 'ECODE_ALREADY_SET', 'Vous avez déjà un e-code. Oublié ? Demandez sa réinitialisation à votre agence');
    }
    this.ecode = { code, failures: 0 };
    return mockDelay(undefined as void, 500);
  }

  cardDetails(cardId: string, code: string): Observable<CardDetails> {
    const card = this.bank.card(cardId);
    if (!card) {
      return mockError(404, 'NOT_FOUND', 'Carte introuvable.');
    }
    if (!this.ecode) {
      return mockError(409, 'ECODE_NOT_SET', 'Créez d\'abord votre e-code');
    }
    if (this.ecode.failures >= 5) {
      return mockError(423, 'ECODE_LOCKED', 'E-code bloqué après 5 essais incorrects : demandez sa réinitialisation à votre agence');
    }
    if (code !== this.ecode.code) {
      this.ecode.failures++;
      const left = 5 - this.ecode.failures;
      return left === 0
        ? mockError(423, 'ECODE_LOCKED', 'E-code bloqué après 5 essais incorrects : demandez sa réinitialisation à votre agence')
        : mockError(422, 'ECODE_INVALID', `E-code incorrect : ${left} essai(s) restant(s)`);
    }
    this.ecode.failures = 0;
    // Demo number built from the masked one (same first 6 and last 4), never a real card.
    const digits = card.maskedPan.replace(/\*/g, '0');
    const expiry = card.expiryMonth && card.expiryYear
      ? `${card.expiryMonth.toString().padStart(2, '0')}/${(card.expiryYear % 100).toString().padStart(2, '0')}` : '12/29';
    return mockDelay<CardDetails>({ cardId, pan: digits, expiry, cvv: '123', cvvAvailable: true }, 700);
  }

  walletQr(cardId: string): Observable<WalletQr> {
    const card = this.bank.card(cardId);
    if (!card?.walletToken) {
      return mockError(404, 'NOT_FOUND', 'Carte absente du portefeuille.');
    }
    if (card.status !== 'ACTIVE') {
      return mockError(409, 'INVALID_STATUS_TRANSITION', 'Carte bloquée : paiement par QR impossible.');
    }
    const fakeCryptogram = Array.from(crypto.getRandomValues(new Uint8Array(32)), (b) => b.toString(16).padStart(2, '0')).join('');
    // Same text as in HTTP mode (CFL-133), read by the merchant terminal (CFL-134): CTI2.<token>.<nonce>.<cryptogram>
    return mockDelay({ payload: `${WALLET_QR_PREFIX}.${card.walletToken}.${uuid()}.${fakeCryptogram}`, expiresAt: new Date(Date.now() + 60000).toISOString() }, 500);
  }

  private changeStatus(cardId: string, status: Card['status']): Observable<Card> {
    const card = this.bank.card(cardId);
    if (!card) {
      return mockError(404, 'NOT_FOUND', 'Carte introuvable.');
    }
    if (card.status === 'OPPOSED' || card.status === 'CLOSED') {
      return mockError(409, 'INVALID_STATUS_TRANSITION', 'Carte en opposition : action impossible.');
    }
    card.status = status;
    if (status === 'OPPOSED') {
      card.walletToken = undefined;
    }
    return mockDelay(card, 600);
  }
}
