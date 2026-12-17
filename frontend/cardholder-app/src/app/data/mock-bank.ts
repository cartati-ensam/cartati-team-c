import { Injectable } from '@angular/core';
import { Role, UserProfile } from '../core/models/auth.model';
import { Account, Card, CardLimits, Cardholder, Operation, OperationType, TransactionStatus } from '../core/models/bank.model';
import { txReference } from '../core/format';

/** Demo logins shown under the login form in mock mode (password rules of user-service: 10+, a-z, A-Z, 0-9). */
export const MOCK_ACCOUNTS: { phone: string; password: string; label: string }[] = [
  { phone: '0612345678', password: 'Salma2026ok', label: 'Client · Salma Alaoui' },
  { phone: '0623456701', password: 'Agent2026ok', label: 'Agent · Youssef Benali' },
  { phone: '0600112233', password: 'Admin2026ok', label: 'Admin · Rachid Amrani' },
  { phone: '0661229014', password: 'Provisoire1', label: 'Client · première connexion' },
  { phone: '0648217709', password: 'peu importe', label: 'Client · compte verrouillé' }
];

/** One bank only (decision 2026-12-17): every card uses the bank BIN 497010. */
export const BIN = '497010';

const HOUR = 3600000;
const DAY = 24 * HOUR;
const at = (daysAgo: number, h: number, m: number) => {
  const d = new Date();
  d.setDate(d.getDate() - daysAgo);
  d.setHours(h, m, 0, 0);
  return d.toISOString();
};
const id = (n: number, prefix = 'c0ffee00') => `${prefix}-0000-4000-8000-${n.toString().padStart(12, '0')}`;

interface MockUser extends UserProfile { password: string }

/**
 * In-memory bank used by every Mock*Api: users (user-service), cardholders and cards (card-service),
 * accounts and operations (issuer-service). One instance for the whole app, so an agent action
 * is visible in the client space of the same browser session.
 */
@Injectable({ providedIn: 'root' })
export class MockBank {
  readonly users: MockUser[] = [];
  readonly holders: Cardholder[] = [];
  readonly accounts: Account[] = [];
  readonly cards: Card[] = [];
  readonly limits = new Map<string, CardLimits>();
  readonly operations: Operation[] = [];
  /** The pending 3-D Secure code shown in C-07 (same as the merchant-web demo terminal). */
  otpCode = '123456';
  otpCreatedAt = Date.now();
  private seq = 100;

  constructor() {
    this.seed();
  }

  nextId(prefix = 'c0ffee00'): string {
    return id(++this.seq, prefix);
  }

  user(userId: string): MockUser | undefined {
    return this.users.find((u) => u.id === userId);
  }

  holderOfUser(userId: string): Cardholder | undefined {
    return this.holders.find((h) => h.userId === userId);
  }

  holder(holderId: string): Cardholder | undefined {
    return this.holders.find((h) => h.id === holderId);
  }

  card(cardId: string): Card | undefined {
    return this.cards.find((c) => c.id === cardId);
  }

  cardsOf(holderId: string): Card[] {
    return this.cards.filter((c) => c.holderId === holderId);
  }

  accountsOf(holderId: string): Account[] {
    return this.accounts.filter((a) => a.holderId === holderId);
  }

  newPan(): { pan: string; masked: string } {
    const body = BIN + Array.from({ length: 9 }, () => Math.floor(Math.random() * 10)).join('');
    const pan = body + luhnDigit(body);
    return { pan, masked: `${pan.slice(0, 6)}******${pan.slice(-4)}` };
  }

  addUser(u: Omit<MockUser, 'id' | 'createdAt' | 'status' | 'mustChangePassword'>): MockUser {
    const user: MockUser = { ...u, id: this.nextId('a11ce000'), createdAt: new Date().toISOString(), status: 'ACTIVE', mustChangePassword: true };
    this.users.unshift(user);
    return user;
  }

  addOperation(op: Omit<Operation, 'id' | 'reference'>): Operation {
    const full: Operation = { ...op, id: this.nextId('0be7a000'), reference: txReference(op.transactionId) };
    this.operations.unshift(full);
    return full;
  }

  private seed(): void {
    const u = (n: number, first: string, last: string, phone: string, role: Role, password: string, extra: Partial<MockUser> = {}): MockUser => ({
      id: id(n, 'a11ce000'), firstName: first, lastName: last, phoneNumber: phone, role, password, status: 'ACTIVE',
      mustChangePassword: false, createdAt: at(40 - n, 9, 0), lastLoginAt: at(n % 4, 8 + n % 9, 2 * n % 60), failedAttempts: 0, ...extra
    });
    this.users.push(
      u(1, 'Rachid', 'Amrani', '0600112233', 'ADMIN', 'Admin2026ok', { lastLoginAt: at(0, 8, 2) }),
      u(2, 'Leila', 'Mansouri', '0688134950', 'ADMIN', 'Admin2026ok'),
      u(3, 'Youssef', 'Benali', '0623456701', 'AGENT', 'Agent2026ok', { lastLoginAt: at(0, 9, 15) }),
      u(4, 'Fatima Zahra', 'Idrissi', '0634567812', 'AGENT', 'Agent2026ok'),
      u(5, 'Hamza', 'Essaadi', '0645678923', 'AGENT', 'Agent2026ok', { status: 'BLOCKED', lastLoginAt: at(15, 17, 40) }),
      u(10, 'Salma', 'Alaoui', '0612345678', 'CLIENT', 'Salma2026ok', { lastLoginAt: at(0, 14, 31), createdBy: 'Youssef Benali', createdAt: at(15, 10, 0) }),
      u(11, 'Karim', 'Bennani', '0661229014', 'CLIENT', 'Provisoire1', { mustChangePassword: true, createdBy: 'Youssef Benali', createdAt: at(19, 11, 0) }),
      u(12, 'Nadia', 'El Idrissi', '0770114582', 'CLIENT', 'Client2026ok', { status: 'BLOCKED', createdBy: 'Fatima Zahra Idrissi', createdAt: at(22, 9, 30) }),
      u(13, 'Youssef', 'Tazi', '0655083371', 'CLIENT', 'Client2026ok', { createdBy: 'Youssef Benali', createdAt: at(3, 16, 0) }),
      u(14, 'Salim', 'Berrada', '0648217709', 'CLIENT', 'Client2026ok', { status: 'BLOCKED', failedAttempts: 5, lockedAt: at(1, 22, 4), lastLoginAt: at(3, 19, 2), createdBy: 'Youssef Benali', createdAt: at(37, 10, 0) }),
      u(15, 'Imane', 'Chraibi', '0630921844', 'CLIENT', 'Client2026ok', { createdBy: 'Fatima Zahra Idrissi', createdAt: at(42, 10, 0) }),
      u(16, 'Omar', 'Fassi', '0761035290', 'CLIENT', 'Client2026ok', { createdBy: 'Youssef Benali', createdAt: at(48, 10, 0) }),
      u(17, 'Hanane', 'Ouazzani', '0677412615', 'CLIENT', 'Client2026ok', { createdBy: 'Youssef Benali', createdAt: at(56, 10, 0) }),
      u(18, 'Mehdi', 'Lahlou', '0619846037', 'CLIENT', 'Client2026ok', { status: 'BLOCKED', createdBy: 'Fatima Zahra Idrissi', createdAt: at(60, 10, 0) }),
      u(19, 'Zineb', 'Kettani', '0692157308', 'CLIENT', 'Client2026ok', { createdBy: 'Youssef Benali', createdAt: at(67, 10, 0) })
    );

    for (const user of this.users.filter((x) => x.role === 'CLIENT')) {
      const hid = user.id.replace('a11ce000', 'b01de000');
      this.holders.push({ id: hid, userId: user.id, firstName: user.firstName, lastName: user.lastName, phoneNumber: user.phoneNumber,
        createdAt: user.createdAt, status: user.status, lockedAt: user.lockedAt, verified: user.lastName !== 'Bennani' });
      const n = Number(user.id.slice(-2));
      this.accounts.push({ id: id(n, 'acc00000'), holderId: hid, type: 'COURANT', number: `0071 ${4400 + n * 3}`, balanceMinor: 250000 + n * 73100, reservedMinor: 0, status: 'OUVERT' });
      if (n !== 10) {
        const masked = `${BIN}******${(1000 + n * 397).toString().slice(-4)}`;
        this.addSeedCard({ id: id(n, 'ca4d0000'), holderId: hid, productType: 'CLASSIC', maskedPan: masked, expiryMonth: 1 + n % 12, expiryYear: 2028,
          status: user.status === 'BLOCKED' && n !== 14 ? 'BLOCKED' : 'ACTIVE', accountId: id(n, 'acc00000'), createdAt: user.createdAt, holderName: `${user.firstName} ${user.lastName}` });
      }
    }

    // Salma Alaoui: the demo client (C-01 … C-12).
    const salma = this.holders.find((h) => h.phoneNumber === '0612345678') as Cardholder;
    const courant = this.accounts.find((a) => a.holderId === salma.id) as Account;
    Object.assign(courant, { number: '0071 4471', balanceMinor: 1248000, reservedMinor: 123456 });
    const prepaidAcc: Account = { id: id(110, 'acc00000'), holderId: salma.id, type: 'PREPAYE', number: '0072 5871', balanceMinor: 86000, reservedMinor: 0, status: 'OUVERT', maxBalanceMinor: 500000 };
    this.accounts.push(prepaidAcc);
    const name = 'Salma Alaoui';
    const classic = this.addSeedCard({ id: id(1, 'ca4d1000'), holderId: salma.id, productType: 'CLASSIC', maskedPan: `${BIN}******1234`, expiryMonth: 12, expiryYear: 2029,
      status: 'ACTIVE', accountId: courant.id, createdAt: at(15, 10, 12), holderName: name, walletToken: 'tok_7Q2F' },
      { dailyLimitMinor: 500000, monthlyLimitMinor: 2000000, usage: { todayMinor: 120000, monthMinor: 845000 } });
    const prepaid = this.addSeedCard({ id: id(2, 'ca4d1000'), holderId: salma.id, productType: 'PREPAID', maskedPan: `${BIN}******5871`, expiryMonth: 6, expiryYear: 2028,
      status: 'ACTIVE', accountId: prepaidAcc.id, createdAt: at(14, 11, 0), holderName: name, balanceMinor: 86000, maxBalanceMinor: 500000, kycLevel: 'VERIFIE', walletToken: 'tok_K91B' },
      { dailyLimitMinor: 200000, monthlyLimitMinor: 500000, usage: { todayMinor: 0, monthMinor: 61400 } });
    const virtual = this.addSeedCard({ id: id(3, 'ca4d1000'), holderId: salma.id, productType: 'VIRTUAL', maskedPan: `${BIN}******0442`, expiryMonth: 12, expiryYear: 2026,
      status: 'ACTIVE', accountId: courant.id, createdAt: at(0, 9, 0), holderName: name, validUntil: new Date(Date.now() + 4 * HOUR + 12 * 60000).toISOString(), maxAmountMinor: 30000 });
    const blocked = this.addSeedCard({ id: id(4, 'ca4d1000'), holderId: salma.id, productType: 'CLASSIC', maskedPan: `${BIN}******7730`, expiryMonth: 3, expiryYear: 2027,
      status: 'BLOCKED', accountId: courant.id, createdAt: at(200, 10, 0), holderName: name });
    this.addSeedCard({ id: id(5, 'ca4d1000'), holderId: salma.id, productType: 'VIRTUAL', maskedPan: `${BIN}******3310`, expiryMonth: 12, expiryYear: 2026,
      status: 'ACTIVE', accountId: courant.id, createdAt: at(1, 17, 50), holderName: name, singleUse: true, used: true, maxAmountMinor: 50000, validUntil: at(1, 18, 4) });

    const op = (card: Card, daysAgo: number, h: number, m: number, merchant: string, type: OperationType, status: TransactionStatus, amount: number, signed: number,
      after: number | undefined, extra: Partial<Operation> = {}) => {
      const tid = id(++this.seq, 'd41a90c2');
      this.operations.push({ id: id(this.seq, '0be7a000'), cardId: card.id, maskedPan: card.maskedPan, transactionId: tid, reference: txReference(tid), type, status,
        merchantName: merchant, amountMinor: amount, signedMinor: signed, balanceAfterMinor: after, at: at(daysAgo, h, m), channel: 'TERMINAL',
        authorizationCode: ['AUTORISEE', 'CAPTUREE', 'REMBOURSEE'].includes(status) && type === 'PAIEMENT' ? `K${(this.seq * 7919).toString(36).toUpperCase().slice(-5)}` : undefined, ...extra });
    };
    op(classic, 0, 14, 32, 'TechStore Casablanca', 'PAIEMENT', 'EN_ATTENTE', 123456, -123456, 1248000);
    op(classic, 0, 10, 36, 'Remboursement · Librairie Al Kitab', 'REMBOURSEMENT', 'REMBOURSEE', 18900, 18900, 1371456);
    op(prepaid, 0, 9, 58, 'Recharge prépayée', 'RECHARGE', 'AUTORISEE', 50000, 50000, 86000, { channel: undefined });
    op(classic, 0, 9, 12, 'TechStore Casablanca', 'PAIEMENT', 'REFUSEE', 499900, 0, undefined, { refusalCode: 'PLAFOND_DEPASSE' });
    op(classic, 1, 9, 41, 'Café Atlas', 'PAIEMENT', 'CAPTUREE', 4200, -4200, 1352556);
    op(classic, 1, 8, 15, 'Librairie Al Kitab', 'PAIEMENT', 'CAPTUREE', 108900, -108900, 1356756, { channel: 'ECOMMERCE',
      refunds: [{ reference: 'RF-2C1D4E8B', at: at(0, 10, 36), amountMinor: 18900, type: 'PARTIEL' }] });
    op(virtual, 1, 7, 50, 'Annulation · TechStore', 'ANNULATION', 'ANNULEE', 7500, 0, undefined);
    op(prepaid, 2, 12, 5, 'Marjane Californie', 'PAIEMENT', 'CAPTUREE', 61400, -61400, 36000);
    op(classic, 3, 18, 20, 'Café Atlas', 'PAIEMENT', 'CAPTUREE', 1250, -1250, 1465656);
    op(classic, 3, 13, 2, 'Pharmacie du Centre', 'PAIEMENT', 'CAPTUREE', 23450, -23450, 1466906);
    op(classic, 4, 20, 45, 'Cinéma Mégarama', 'PAIEMENT', 'CAPTUREE', 16000, -16000, 1490356, { channel: 'WALLET_QR' });
    op(blocked, 5, 11, 30, 'Station Afriquia', 'PAIEMENT', 'REFUSEE', 45000, 0, undefined, { refusalCode: 'CARTE_BLOQUEE' });
    op(classic, 6, 19, 10, 'Restaurant Dar Mima', 'PAIEMENT', 'CAPTUREE', 68000, -68000, 1506356);
    op(prepaid, 7, 15, 0, 'Recharge prépayée', 'RECHARGE', 'AUTORISEE', 100000, 100000, 97400, { channel: undefined });
    op(classic, 8, 9, 20, 'Dépôt en agence', 'DEPOT', 'AUTORISEE', 500000, 500000, 1574356, { channel: undefined });
    op(classic, 9, 17, 45, 'Zara Morocco Mall', 'PAIEMENT', 'CAPTUREE', 79900, -79900, 1074356, { channel: 'ECOMMERCE' });
    op(classic, 10, 12, 30, 'Café Atlas', 'PAIEMENT', 'CAPTUREE', 3800, -3800, 1154256);
    op(classic, 11, 21, 15, 'Glovo', 'PAIEMENT', 'REFUSEE', 99000, 0, undefined, { refusalCode: 'SUSPICION_FRAUDE', channel: 'ECOMMERCE' });
    this.operations.sort((a, b) => b.at.localeCompare(a.at));
  }

  private addSeedCard(card: Card, limits?: CardLimits): Card {
    this.cards.push(card);
    this.limits.set(card.id, limits ?? { dailyLimitMinor: 500000, monthlyLimitMinor: 2000000, usage: { todayMinor: 0, monthMinor: 0 } });
    return card;
  }
}

/** Luhn check digit for a partial number. */
export function luhnDigit(body: string): string {
  let sum = 0;
  [...body].reverse().forEach((ch, i) => {
    let d = Number(ch);
    if (i % 2 === 0) {
      d *= 2;
      if (d > 9) {
        d -= 9;
      }
    }
    sum += d;
  });
  return String((10 - (sum % 10)) % 10);
}

export { DAY, HOUR };
