import { Injectable, inject } from '@angular/core';
import { HttpClient, HttpParams } from '@angular/common/http';
import { Observable, catchError, forkJoin, map, of, switchMap } from 'rxjs';
import { environment } from '../../../environments/environment';
import { UserProfile } from '../../core/models/auth.model';
import { Account, Card, CardLimits, Cardholder, ProductType } from '../../core/models/bank.model';
import { errorMessage } from '../missing-endpoint';
import { demoTempPassword, formatAmount, relativeDate, uuid } from '../../core/format';
import { AuthService } from '../../core/auth/auth.service';
import { BackendAccount, toAccount } from '../client/account-mapper';
import { MockBank } from '../mock-bank';
import { mockDelay, mockError } from '../mock-delay';
import { Page } from '../client/client.api';

export type ClientStatusFilter = 'ALL' | 'ACTIVE' | 'BLOCKED';

export interface ClientRow {
  holder: Cardholder;
  cardCount: number;
  balanceMinor: number;
  /** "Carte émise · aujourd'hui 10:12" (G-01 recent clients). */
  lastAction: string;
}

export interface AgentStats {
  clients: number;
  createdThisMonth: number;
  cardsIssuedThisMonth: number;
  opposedCards: number;
}

/** G-03: new client (CreateUserRequest of user-service + first account). */
export interface NewClientRequest {
  firstName: string;
  lastName: string;
  phoneNumber: string;
  email?: string;
  nationalId: string;
  openAccount: boolean;
  initialDepositMinor: number;
}

export interface NewClientResult {
  user: UserProfile;
  holder: Cardholder;
  account?: Account;
  temporaryPassword: string;
}

export interface ClientFile {
  holder: Cardholder;
  user?: UserProfile;
  accounts: Account[];
  /** Set when the accounts could not be read: unknown is not the same as "no account". */
  accountsError?: string;
  cards: Card[];
}

/** G-05: issue a card. The PAN never reaches the agent screen: only the masked PAN is shown. */
export interface IssueCardRequest {
  holderId: string;
  accountId: string;
  productType: ProductType;
  /** PREPAID only: decides the maximum balance (card-service: ANONYMOUS 2 000 MAD, VERIFIED 20 000 MAD). */
  kycLevel?: 'ANONYME' | 'VERIFIE';
  dailyLimitMinor: number;
  monthlyLimitMinor: number;
}

/** card-service prepaid ceilings (cartati.card.prepaid in application.yml), in cents. */
export const PREPAID_MAX_BALANCE = { ANONYME: 200000, VERIFIE: 2000000 } as const;

/**
 * card-service PrepaidClosureResponse (CFL-123): the closed card and what the bank paid out.
 * TRANSFER: moved to targetAccountId; CASH: handed over at the counter.
 */
export interface PrepaidClosure {
  card: Card;
  paidOutMinor: number;
  payout: 'TRANSFER' | 'CASH';
  targetAccountId?: string;
  closedAt: string;
}

/** card-service IssuedCardResponse: for an AGENT the card only, never pan nor cvv (CFL-120). */
interface IssuedCardResponse { card: Card }

/**
 * Agent space (role AGENT).
 * user-service (P7 Mouad): create the CLIENT user. card-service (P6 Soufiane): cardholder, cards.
 * issuer-service (P5 Btissam): accounts and deposits.
 */
export abstract class AgentApi {
  abstract stats(): Observable<AgentStats>;
  abstract recentClients(): Observable<ClientRow[]>;
  abstract search(query: string, status: ClientStatusFilter, page: number, size: number): Observable<Page<ClientRow>>;
  abstract createClient(request: NewClientRequest): Observable<NewClientResult>;
  abstract clientFile(holderId: string): Observable<ClientFile>;
  /** The issuer keys accounts by the person (users.id), so the agent passes the whole cardholder. */
  abstract openAccount(holder: Cardholder, type: Account['type'], idempotencyKey?: string): Observable<Account>;
  abstract issueCard(request: IssueCardRequest): Observable<Card>;
  abstract deposit(account: Account, amountMinor: number, idempotencyKey?: string): Observable<Account>;
  abstract blockCard(cardId: string): Observable<Card>;
  abstract unblockCard(cardId: string): Observable<Card>;
  /** CFL-123: closes a prepaid card; its balance goes to targetAccountId (a current account) or in cash. */
  abstract closePrepaidCard(cardId: string, targetAccountId?: string): Observable<PrepaidClosure>;
  abstract blockClient(userId: string): Observable<UserProfile>;
  /** CFL-167: resets the holder's e-code (forgotten or locked); the agent never sees it, the client chooses a new one. */
  abstract resetEcode(holderId: string): Observable<void>;
}

interface CreatedUserResponse { user: UserProfile; temporaryPassword: string }

/** card-service (CFL-155) GET /api/cardholders: one row. Names and phone are null for holders created before CFL-155. */
interface CardholderRowResponse {
  id: string;
  userId: string;
  firstName: string | null;
  lastName: string | null;
  phoneNumber: string | null;
  cardsCount: number;
  maskedPans: string[];
  latestCardAt: string | null;
  createdAt: string;
}

/** card-service PageResponse: `page` is the page number (Page<T> calls it `number`). */
interface PageResponse<T> { content: T[]; page: number; size: number; totalElements: number; totalPages: number }

interface CardholderResponse { id: string; userId: string; firstName: string | null; lastName: string | null;
  phoneNumber: string | null; createdAt: string }

@Injectable()
export class HttpAgentApi extends AgentApi {
  private readonly http = inject(HttpClient);
  private readonly base = `${environment.gatewayBaseUrl}/api`;

  /** Exists (CFL-155): GET /api/cardholders/stats, AGENT or ADMIN. "This month" is the UTC month. */
  stats(): Observable<AgentStats> {
    return this.http.get<AgentStats>(`${this.base}/cardholders/stats`);
  }

  /** Exists (CFL-155): the first page of GET /api/cardholders, newest first. */
  recentClients(): Observable<ClientRow[]> {
    return this.search('', 'ALL', 0, 5).pipe(map((p) => p.content));
  }

  /**
   * Exists (CFL-155): GET /api/cardholders?q=&page=&size=, AGENT or ADMIN. q matches a name (both orders),
   * part of a phone or the last 4 digits of a card. The status (ACTIVE / BLOCKED) belongs to user-service:
   * it is read per row from GET /api/users/{userId}, and the status filter only applies to the current page.
   * TODO(MISSING-ENDPOINT: USR-04) a server-side status filter, so that totals count only the chosen status.
   */
  search(query: string, status: ClientStatusFilter, page: number, size: number): Observable<Page<ClientRow>> {
    const params = new HttpParams().set('q', query.trim()).set('page', page).set('size', size);
    return this.http.get<PageResponse<CardholderRowResponse>>(`${this.base}/cardholders`, { params }).pipe(
      switchMap((p) => (p.content.length ? forkJoin(p.content.map((r) => this.toClientRow(r))) : of([] as ClientRow[])).pipe(
        map((rows) => ({
          content: status === 'ALL' ? rows : rows.filter((r) => r.holder.status === status),
          totalElements: p.totalElements,
          totalPages: Math.max(1, p.totalPages),
          number: p.page,
          size: p.size
        }))
      ))
    );
  }

  /** The user-service account gives the status chip, and the names when card-service has none (old holders). */
  private toClientRow(r: CardholderRowResponse): Observable<ClientRow> {
    return this.http.get<UserProfile>(`${this.base}/users/${r.userId}`).pipe(
      catchError(() => of(undefined)),
      map((user) => {
        const holder = { id: r.id, userId: r.userId, createdAt: r.createdAt,
          firstName: r.firstName ?? user?.firstName ?? '', lastName: r.lastName ?? user?.lastName ?? '',
          phoneNumber: r.phoneNumber ?? user?.phoneNumber ?? '',
          // unknown when user-service could not be read: shown as active, the client file reloads it
          status: user?.status ?? 'ACTIVE' } as Cardholder;
        const last = r.latestCardAt && r.latestCardAt > r.createdAt
          ? { at: r.latestCardAt, text: 'Carte émise' } : { at: r.createdAt, text: 'Création' };
        // TODO(MISSING-ENDPOINT: ISS-02) the balance of the holder's accounts: 0 until issuer-service exposes it.
        return { holder, cardCount: r.cardsCount, balanceMinor: 0, lastAction: `${last.text} · ${relativeDate(last.at).toLowerCase()}` };
      })
    );
  }

  /**
   * Exists: POST /api/users (role CLIENT, returns the temporary password once), then POST /api/cardholders
   * with the same name and phone (card-service keeps a copy for the search, CFL-155).
   * The first account, the card and the initial deposit are separate calls (openAccount, issueCard, deposit).
   */
  createClient(request: NewClientRequest): Observable<NewClientResult> {
    const body = { phoneNumber: request.phoneNumber, firstName: request.firstName, lastName: request.lastName,
      email: request.email || null, nationalId: request.nationalId, role: 'CLIENT' };
    return this.http.post<CreatedUserResponse>(`${this.base}/users`, body).pipe(
      switchMap((created) => this.http.post<CardholderResponse>(`${this.base}/cardholders`, { userId: created.user.id,
        firstName: created.user.firstName, lastName: created.user.lastName, phoneNumber: created.user.phoneNumber }).pipe(
        map((h) => ({
          user: created.user,
          temporaryPassword: created.temporaryPassword,
          holder: { id: h.id, userId: h.userId, createdAt: h.createdAt, firstName: created.user.firstName, lastName: created.user.lastName,
            phoneNumber: created.user.phoneNumber, status: created.user.status } as Cardholder
        }))
      ))
    );
  }

  /**
   * GET /api/cardholders/{id} + /cards (card-service), then the person (user-service) and their accounts (issuer-service).
   * The file still opens when the accounts cannot be read: accountsError says why.
   */
  clientFile(holderId: string): Observable<ClientFile> {
    return forkJoin({
      holder: this.http.get<Cardholder>(`${this.base}/cardholders/${holderId}`),
      cards: this.http.get<Card[]>(`${this.base}/cardholders/${holderId}/cards`)
    }).pipe(switchMap(({ holder, cards }) => forkJoin({
      user: this.http.get<UserProfile>(`${this.base}/users/${holder.userId}`),
      loaded: this.accountsOf(holder)
    }).pipe(
      map(({ user, loaded }) => ({ holder: { ...holder, firstName: user.firstName, lastName: user.lastName, phoneNumber: user.phoneNumber, status: user.status }, user, cards, ...loaded }))
    )));
  }

  /** GET /api/issuer/accounts?ownerUserId= (AGENT or ADMIN), oldest first. The issuer keys accounts by users.id. */
  private accountsOf(holder: Cardholder): Observable<Pick<ClientFile, 'accounts' | 'accountsError'>> {
    return this.http.get<BackendAccount[]>(`${this.base}/issuer/accounts`, { params: { ownerUserId: holder.userId } }).pipe(
      map((list) => ({ accounts: list.map((a) => toAccount(a, holder.id)) })),
      catchError((e) => of({ accounts: [], accountsError: errorMessage(e) }))
    );
  }

  /**
   * Exists (CFL-75, issuer-service P5 Btissam): POST /api/issuer/accounts. The agent is the X-User-Id set by the gateway.
   * The Idempotency-Key is new for each call: the button is disabled while a call runs.
   */
  openAccount(holder: Cardholder, type: Account['type'], idempotencyKey = uuid()): Observable<Account> {
    const body = { ownerUserId: holder.userId, type: type === 'PREPAYE' ? 'PREPAID' : 'CHECKING', currency: 'MAD' };
    return this.http.post<BackendAccount>(`${this.base}/issuer/accounts`, body, { headers: { 'Idempotency-Key': idempotencyKey } })
      .pipe(map((a) => toAccount(a, holder.id)));
  }

  /**
   * Exists (CFL-120): POST /api/cards with the product, the KYC level (PREPAID) and the starting limits.
   * card-service sees the AGENT role and answers the card only: the agent never sees the full number nor the CVV.
   */
  issueCard(request: IssueCardRequest): Observable<Card> {
    const body = { holderId: request.holderId, accountId: request.accountId, productType: request.productType,
      kycLevel: request.productType === 'PREPAID' ? (request.kycLevel === 'ANONYME' ? 'ANONYMOUS' : 'VERIFIED') : null,
      dailyLimitMinor: request.dailyLimitMinor, monthlyLimitMinor: request.monthlyLimitMinor };
    return this.http.post<IssuedCardResponse>(`${this.base}/cards`, body).pipe(map((r) => r.card));
  }

  /** Exists (CFL-156, issuer-service P5 Btissam): POST /api/issuer/accounts/{id}/deposits, cash at the agency. */
  deposit(account: Account, amountMinor: number, idempotencyKey = uuid()): Observable<Account> {
    return this.http.post<BackendAccount>(`${this.base}/issuer/accounts/${account.id}/deposits`,
      { amountMinor, currency: 'MAD', label: 'Dépôt en agence' }, { headers: { 'Idempotency-Key': idempotencyKey } })
      .pipe(map((a) => ({ ...toAccount(a, account.holderId), maxBalanceMinor: account.maxBalanceMinor })));
  }

  /** Exists: POST /api/cards/{id}/block */
  blockCard(cardId: string): Observable<Card> {
    return this.http.post<Card>(`${this.base}/cards/${cardId}/block`, { reason: 'Blocage en agence' });
  }

  /** Exists: POST /api/cards/{id}/unblock */
  unblockCard(cardId: string): Observable<Card> {
    return this.http.post<Card>(`${this.base}/cards/${cardId}/unblock`, { reason: 'Déblocage en agence' });
  }

  /**
   * Exists (CFL-123): POST /api/cards/{id}/close, AGENT or ADMIN. card-service asks issuer-service to pay out
   * the balance first: 409 HOLD_PENDING while a payment is not captured, 503 ISSUER_UNAVAILABLE without answer.
   */
  closePrepaidCard(cardId: string, targetAccountId?: string): Observable<PrepaidClosure> {
    return this.http.post<PrepaidClosure>(`${this.base}/cards/${cardId}/close`, targetAccountId ? { targetAccountId } : {});
  }

  /** PATCH /api/users/{id}/block exists but is ADMIN only: an AGENT gets 403 (see USR-02 notes). */
  blockClient(userId: string): Observable<UserProfile> {
    return this.http.patch<UserProfile>(`${this.base}/users/${userId}/block`, {});
  }

  /** Exists (CFL-167): DELETE /api/cardholders/{id}/ecode, AGENT or ADMIN, 204 (also with nothing to reset). */
  resetEcode(holderId: string): Observable<void> {
    return this.http.delete<void>(`${this.base}/cardholders/${holderId}/ecode`);
  }
}

@Injectable()
export class MockAgentApi extends AgentApi {
  private readonly bank = inject(MockBank);
  private readonly auth = inject(AuthService);

  stats(): Observable<AgentStats> {
    const now = new Date();
    const thisMonth = (iso: string) => { const d = new Date(iso); return d.getMonth() === now.getMonth() && d.getFullYear() === now.getFullYear(); };
    return mockDelay<AgentStats>({
      clients: this.bank.holders.length,
      createdThisMonth: this.bank.holders.filter((h) => thisMonth(h.createdAt)).length,
      cardsIssuedThisMonth: this.bank.cards.filter((c) => c.productType !== 'VIRTUAL' && thisMonth(c.createdAt)).length,
      opposedCards: this.bank.cards.filter((c) => c.status === 'OPPOSED').length
    }, 500);
  }

  recentClients(): Observable<ClientRow[]> {
    const rows = [...this.bank.holders].sort((a, b) => b.createdAt.localeCompare(a.createdAt)).slice(0, 5).map((h) => this.row(h));
    return mockDelay(rows, 450);
  }

  search(query: string, status: ClientStatusFilter, page: number, size: number): Observable<Page<ClientRow>> {
    const q = query.trim().toLowerCase();
    const digits = q.replace(/\D/g, '');
    const all = [...this.bank.holders].sort((a, b) => b.createdAt.localeCompare(a.createdAt)).filter((h) => {
      if (status !== 'ALL' && h.status !== status) {
        return false;
      }
      if (!q) {
        return true;
      }
      const name = `${h.firstName} ${h.lastName}`.toLowerCase();
      return name.includes(q) || (digits.length >= 3 && h.phoneNumber.includes(digits))
        || (digits.length === 4 && this.bank.cardsOf(h.id).some((c) => c.maskedPan.endsWith(digits)));
    });
    const start = page * size;
    return mockDelay({ content: all.slice(start, start + size).map((h) => this.row(h)), totalElements: all.length,
      totalPages: Math.max(1, Math.ceil(all.length / size)), number: page, size }, 350);
  }

  createClient(request: NewClientRequest): Observable<NewClientResult> {
    const phone = request.phoneNumber.replace(/\D/g, '');
    if (this.bank.users.some((u) => u.phoneNumber === phone)) {
      return mockError(409, 'IDEMPOTENCY_CONFLICT', 'Un utilisateur existe déjà avec ce numéro de téléphone.', 800);
    }
    const temporaryPassword = demoTempPassword();
    const me = this.auth.session()?.userId;
    const creator = me ? this.bank.user(me) : undefined;
    const user = this.bank.addUser({ firstName: request.firstName.trim(), lastName: request.lastName.trim(), phoneNumber: phone,
      email: request.email || undefined, nationalId: request.nationalId.toUpperCase(), role: 'CLIENT', password: temporaryPassword,
      createdBy: creator ? `${creator.firstName} ${creator.lastName}` : undefined });
    const holder: Cardholder = { id: this.bank.nextId('b01de000'), userId: user.id, firstName: user.firstName, lastName: user.lastName,
      phoneNumber: phone, createdAt: user.createdAt, status: 'ACTIVE', verified: true };
    this.bank.holders.unshift(holder);
    let account: Account | undefined;
    if (request.openAccount) {
      account = { id: this.bank.nextId('acc00000'), holderId: holder.id, type: 'COURANT', number: `0071 ${4500 + this.bank.accounts.length}`,
        balanceMinor: request.initialDepositMinor, reservedMinor: 0, status: 'OUVERT' };
      this.bank.accounts.push(account);
    }
    const { password: _password, ...profile } = user;
    return mockDelay({ user: profile, holder, account, temporaryPassword }, 1100);
  }

  clientFile(holderId: string): Observable<ClientFile> {
    const holder = this.bank.holder(holderId);
    if (!holder) {
      return mockError(404, 'NOT_FOUND', 'Client introuvable.');
    }
    const u = this.bank.user(holder.userId);
    let user: UserProfile | undefined;
    if (u) {
      const { password: _password, ...profile } = u;
      user = profile;
    }
    return mockDelay({ holder, user, accounts: this.bank.accountsOf(holderId), cards: this.bank.cardsOf(holderId) }, 500);
  }

  openAccount(holder: Cardholder, type: Account['type']): Observable<Account> {
    const holderId = holder.id;
    const account: Account = { id: this.bank.nextId('acc00000'), holderId, type, number: `00${type === 'COURANT' ? 71 : 72} ${4500 + this.bank.accounts.length}`,
      balanceMinor: 0, reservedMinor: 0, status: 'OUVERT', maxBalanceMinor: type === 'PREPAYE' ? 500000 : undefined };
    this.bank.accounts.push(account);
    return mockDelay(account, 700);
  }

  issueCard(request: IssueCardRequest): Observable<Card> {
    const holder = this.bank.holder(request.holderId);
    const account = this.bank.accounts.find((a) => a.id === request.accountId);
    if (!holder || !account) {
      return mockError(404, 'NOT_FOUND', 'Client ou compte introuvable.');
    }
    if (request.productType === 'PREPAID' && account.type !== 'PREPAYE') {
      return mockError(400, 'VALIDATION_ERROR', 'Une carte prépayée doit être adossée à un compte prépayé.', 600);
    }
    if (request.dailyLimitMinor > request.monthlyLimitMinor) {
      return mockError(400, 'VALIDATION_ERROR', 'Le plafond journalier ne peut pas dépasser le plafond mensuel.', 600);
    }
    const now = new Date();
    const { masked } = this.bank.newPan(); // the full PAN is dropped here: an agent never sees it
    const card: Card = { id: this.bank.nextId('ca4d3000'), holderId: holder.id, productType: request.productType, maskedPan: masked,
      expiryMonth: now.getMonth() + 1, expiryYear: now.getFullYear() + 4, status: 'ACTIVE', accountId: account.id, createdAt: now.toISOString(),
      holderName: `${holder.firstName} ${holder.lastName}`,
      balanceMinor: request.productType === 'PREPAID' ? account.balanceMinor : undefined,
      maxBalanceMinor: request.productType === 'PREPAID' ? account.maxBalanceMinor : undefined,
      kycLevel: request.productType === 'PREPAID' ? (request.kycLevel ?? 'VERIFIE') : undefined };
    if (request.productType === 'PREPAID') {
      account.maxBalanceMinor = PREPAID_MAX_BALANCE[card.kycLevel!];
      card.maxBalanceMinor = account.maxBalanceMinor;
    }
    this.bank.cards.push(card);
    const limits: CardLimits = { dailyLimitMinor: request.dailyLimitMinor, monthlyLimitMinor: request.monthlyLimitMinor, usage: { todayMinor: 0, monthMinor: 0 } };
    this.bank.limits.set(card.id, limits);
    return mockDelay(card, 1000);
  }

  deposit(target: Account, amountMinor: number): Observable<Account> {
    const account = this.bank.accounts.find((a) => a.id === target.id);
    if (!account) {
      return mockError(404, 'NOT_FOUND', 'Compte introuvable.');
    }
    if (amountMinor <= 0) {
      return mockError(400, 'VALIDATION_ERROR', 'Le montant doit être positif.', 500);
    }
    if (account.maxBalanceMinor && account.balanceMinor + amountMinor > account.maxBalanceMinor) {
      return mockError(400, 'VALIDATION_ERROR', `Le solde dépasserait le maximum du compte (${formatAmount(account.maxBalanceMinor)} MAD).`, 600);
    }
    account.balanceMinor += amountMinor;
    const card = this.bank.cards.find((c) => c.accountId === account.id);
    if (card) {
      if (card.productType === 'PREPAID') {
        card.balanceMinor = account.balanceMinor;
      }
      this.bank.addOperation({ cardId: card.id, maskedPan: card.maskedPan, transactionId: uuid(), type: 'DEPOT', status: 'AUTORISEE',
        merchantName: 'Dépôt en agence', amountMinor, signedMinor: amountMinor, balanceAfterMinor: account.balanceMinor, at: new Date().toISOString() });
    }
    return mockDelay(account, 800);
  }

  blockCard(cardId: string): Observable<Card> {
    return this.setCard(cardId, 'BLOCKED');
  }

  unblockCard(cardId: string): Observable<Card> {
    return this.setCard(cardId, 'ACTIVE');
  }

  /** CFL-167 mock: nothing to check, the e-code lives in the client's mock session. */
  resetEcode(_holderId: string): Observable<void> {
    return mockDelay(undefined as void, 500);
  }

  closePrepaidCard(cardId: string, targetAccountId?: string): Observable<PrepaidClosure> {
    const card = this.bank.card(cardId);
    if (!card) {
      return mockError(404, 'CARD_NOT_FOUND', 'Carte introuvable.');
    }
    if (card.productType !== 'PREPAID') {
      return mockError(422, 'CARD_NOT_PREPAID', 'Seule une carte prépayée se clôture avec remboursement du solde.', 500);
    }
    const account = this.bank.accounts.find((a) => a.id === card.accountId);
    const target = targetAccountId ? this.bank.accounts.find((a) => a.id === targetAccountId) : undefined;
    if (!account || (targetAccountId && (!target || target.type !== 'COURANT' || target.holderId !== account.holderId))) {
      return mockError(422, 'VALIDATION_ERROR', 'Compte de destination invalide.', 500);
    }
    if (account.reservedMinor > 0) {
      return mockError(409, 'HOLD_PENDING', 'Un paiement n\'est pas encore débité sur cette carte : réessayez plus tard.', 700);
    }
    const paidOutMinor = account.status === 'FERME' ? 0 : account.balanceMinor;
    if (target && paidOutMinor > 0) {
      target.balanceMinor += paidOutMinor;
    }
    account.balanceMinor = 0;
    account.status = 'FERME';
    card.balanceMinor = 0;
    if (card.status !== 'OPPOSED') {
      card.status = 'CLOSED';
    }
    // its virtual cards debit the same account: closed with it, like card-service does
    this.bank.cards.filter((c) => c.productType === 'VIRTUAL' && c.accountId === account.id && c.status !== 'OPPOSED')
      .forEach((c) => (c.status = 'CLOSED'));
    return mockDelay<PrepaidClosure>({ card, paidOutMinor, payout: target ? 'TRANSFER' : 'CASH', targetAccountId: target?.id,
      closedAt: new Date().toISOString() }, 900);
  }

  blockClient(userId: string): Observable<UserProfile> {
    const user = this.bank.user(userId);
    if (!user) {
      return mockError(404, 'NOT_FOUND', 'Utilisateur introuvable.');
    }
    user.status = 'BLOCKED';
    const holder = this.bank.holderOfUser(userId);
    if (holder) {
      holder.status = 'BLOCKED';
    }
    const { password: _password, ...profile } = user;
    return mockDelay(profile, 700);
  }

  private setCard(cardId: string, status: Card['status']): Observable<Card> {
    const card = this.bank.card(cardId);
    if (!card) {
      return mockError(404, 'NOT_FOUND', 'Carte introuvable.');
    }
    if (card.status === 'OPPOSED' || card.status === 'CLOSED') {
      return mockError(409, 'INVALID_STATUS_TRANSITION', 'Carte en opposition : action impossible.');
    }
    card.status = status;
    return mockDelay(card, 600);
  }

  private row(h: Cardholder): ClientRow {
    const cards = this.bank.cardsOf(h.id);
    const ids = new Set(cards.map((c) => c.id));
    const lastOp = this.bank.operations.find((o) => ids.has(o.cardId) && (o.type === 'DEPOT' || o.type === 'RECHARGE'));
    const lastCard = [...cards].filter((c) => c.productType !== 'VIRTUAL').sort((a, b) => b.createdAt.localeCompare(a.createdAt))[0];
    const events = [
      { at: h.createdAt, text: 'Création' },
      ...(lastCard ? [{ at: lastCard.createdAt, text: lastCard.status === 'BLOCKED' ? 'Carte bloquée' : 'Carte émise' }] : []),
      ...(lastOp ? [{ at: lastOp.at, text: `${lastOp.type === 'DEPOT' ? 'Dépôt' : 'Recharge'} ${formatAmount(lastOp.amountMinor)} MAD` }] : [])
    ].sort((a, b) => b.at.localeCompare(a.at));
    return {
      holder: h,
      cardCount: cards.length,
      balanceMinor: this.bank.accountsOf(h.id).reduce((s, a) => s + a.balanceMinor, 0),
      lastAction: `${events[0].text} · ${relativeDate(events[0].at).toLowerCase()}`
    };
  }
}
