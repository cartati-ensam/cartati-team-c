import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { AuthService } from '../core/auth/auth.service';
import { Account, Card, Cardholder, VirtualCardReveal } from '../core/models/bank.model';
import { HttpAgentApi } from './agent/agent.api';
import { HttpClientApi, TopupResult } from './client/client.api';
import { errorMessage } from './missing-endpoint';

/** CFL-127: virtual card, agent issuance and prepaid top-up against a fake card-service and issuer-service. */
describe('HTTP calls of CFL-127', () => {
  const api = 'http://localhost:8080/api';
  const KEY = '0b9f5a0e-3c1d-4d6e-9f3a-2b7c8d9e0f11';
  let agent: HttpAgentApi;
  let client: HttpClientApi;
  let http: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [HttpAgentApi, HttpClientApi, provideHttpClient(), provideHttpClientTesting(),
        { provide: AuthService, useValue: { session: signal({ userId: 'u1' }) } }]
    });
    agent = TestBed.inject(HttpAgentApi);
    client = TestBed.inject(HttpClientApi);
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  const cardResponse = (productType: string, extra: Partial<Card> = {}) => ({
    id: 'c9', holderId: 'h1', productType, maskedPan: '497012******4242', expiryMonth: 12, expiryYear: 2026,
    status: 'ACTIVE', accountId: 'a1', createdAt: '2026-12-19T10:00:00Z', ...extra
  });
  const holder: Cardholder = { id: 'h1', userId: 'u1', firstName: 'Salma', lastName: 'Bennani', phoneNumber: '0612345678',
    createdAt: '2026-12-01T09:00:00Z', status: 'ACTIVE' } as Cardholder;

  describe('createVirtual()', () => {
    it('sends the card-service rules and the Idempotency-Key, and keeps the rules on the card', () => {
      let reveal: VirtualCardReveal | undefined;
      client.createVirtual('h1', { parentCardId: 'p1', validity: 'ONCE', maxAmountMinor: 30_000, merchantId: 'MARJANE_01' }, KEY)
        .subscribe((r) => (reveal = r));

      const req = http.expectOne(`${api}/cards/virtual`);
      expect(req.request.method).toBe('POST');
      expect(req.request.headers.get('Idempotency-Key')).toBe(KEY);
      expect(req.request.body).toEqual({ parentCardId: 'p1', singleUse: true, validityHours: 24, maxAmountMinor: 30_000, merchantId: 'MARJANE_01' });
      req.flush({
        card: cardResponse('VIRTUAL'),
        rules: { parentCardId: 'p1', singleUse: true, maxAmountMinor: 30_000, merchantId: 'MARJANE_01', validUntil: '2026-12-20T10:00:00Z' },
        pan: '4970120000004242', cvv: '123'
      }, { status: 201, statusText: 'Created' });

      expect(reveal?.pan).toBe('4970120000004242');
      expect(reveal?.cvv).toBe('123');
      expect(reveal?.card.singleUse).toBeTrue();
      expect(reveal?.card.merchantId).toBe('MARJANE_01');
      expect(reveal?.card.validUntil).toBe('2026-12-20T10:00:00Z');
      expect(reveal?.expiry).toMatch(/^\d{2}\/\d{2} \d{2}:\d{2}$/);
      expect(JSON.stringify(reveal?.card)).not.toContain('4970120000004242');
    });

    it('maps a timed card to singleUse false and sends no merchant when the card works everywhere', () => {
      client.createVirtual('h1', { parentCardId: 'p1', validity: 'H6', maxAmountMinor: 10_000 }, KEY).subscribe();
      const req = http.expectOne(`${api}/cards/virtual`);
      expect(req.request.body).toEqual({ parentCardId: 'p1', singleUse: false, validityHours: 6, maxAmountMinor: 10_000, merchantId: null });
      req.flush({ card: cardResponse('VIRTUAL'), rules: { parentCardId: 'p1', singleUse: false, maxAmountMinor: 10_000, validUntil: '2026-12-19T16:00:00Z' },
        pan: '4970120000004242', cvv: '123' });
    });

    it('fails on a replay (200 without number): there is nothing left to reveal', () => {
      let message = '';
      client.createVirtual('h1', { parentCardId: 'p1', validity: 'H1', maxAmountMinor: 10_000 }, KEY)
        .subscribe({ error: (e) => (message = errorMessage(e)) });
      http.expectOne(`${api}/cards/virtual`).flush({
        card: cardResponse('VIRTUAL'), rules: { parentCardId: 'p1', singleUse: false, maxAmountMinor: 10_000, validUntil: '2026-12-19T11:00:00Z' }
      });
      expect(message).toContain('déjà été créée');
    });
  });

  describe('topup()', () => {
    it('posts the top-up to issuer-service with a UUID Idempotency-Key', () => {
      let result: TopupResult | undefined;
      client.topup('c2', 20_000, 'a1', KEY).subscribe((r) => (result = r));

      const req = http.expectOne(`${api}/issuer/prepaid/c2/topup`);
      expect(req.request.method).toBe('POST');
      expect(req.request.headers.get('Idempotency-Key')).toBe(KEY);
      expect(req.request.body).toEqual({ sourceAccountId: 'a1', amountMinor: 20_000, currency: 'MAD' });
      req.flush({ topupId: KEY, cardId: 'c2', amountMinor: 20_000, prepaidBalanceMinor: 106_000, sourceAvailableMinor: 400_000, createdAt: '2026-12-19T10:00:00Z' });

      expect(result?.prepaidBalanceMinor).toBe(106_000);
      expect(result?.sourceAvailableMinor).toBe(400_000);
    });

    it('shows a clear message when the max balance would be exceeded', () => {
      let message = '';
      client.topup('c2', 9_000_000, 'a1', KEY).subscribe({ error: (e) => (message = errorMessage(e)) });
      http.expectOne(`${api}/issuer/prepaid/c2/topup`).flush(
        { code: 'MAX_BALANCE_EXCEEDED', title: 'Plafond de solde dépassé', detail: 'Le solde dépasserait le plafond de la carte prépayée' },
        { status: 422, statusText: 'Unprocessable Entity' });
      expect(message).toContain('plafond');
    });
  });

  describe('agent issuance', () => {
    it('openAccount() opens the account for the person (users.id), not the cardholder id', () => {
      let account: Account | undefined;
      agent.openAccount(holder, 'PREPAYE', KEY).subscribe((a) => (account = a));

      const req = http.expectOne(`${api}/issuer/accounts`);
      expect(req.request.headers.get('Idempotency-Key')).toBe(KEY);
      expect(req.request.body).toEqual({ ownerUserId: 'u1', type: 'PREPAID', currency: 'MAD' });
      req.flush({ id: 'a2', type: 'PREPAID', status: 'OPEN', balanceMinor: 0, holdMinor: 0, availableMinor: 0, currency: 'MAD' },
        { status: 201, statusText: 'Created' });

      expect(account?.id).toBe('a2');
      expect(account?.type).toBe('PREPAYE');
      expect(account?.holderId).toBe('h1');
    });

    it('issueCard() sends the product, the KYC level and the limits, and returns the masked card only', () => {
      let card: Card | undefined;
      agent.issueCard({ holderId: 'h1', accountId: 'a2', productType: 'PREPAID', kycLevel: 'VERIFIE', dailyLimitMinor: 300_000, monthlyLimitMinor: 1_000_000 })
        .subscribe((c) => (card = c));

      const req = http.expectOne(`${api}/cards`);
      expect(req.request.body).toEqual({ holderId: 'h1', accountId: 'a2', productType: 'PREPAID', kycLevel: 'VERIFIED',
        dailyLimitMinor: 300_000, monthlyLimitMinor: 1_000_000 });
      req.flush({ card: cardResponse('PREPAID', { maskedPan: '497011******1111', accountId: 'a2' }) }, { status: 201, statusText: 'Created' });

      expect(card?.maskedPan).toBe('497011******1111');
      expect(Object.keys(card ?? {})).not.toContain('pan');
    });

    it('issueCard() sends no KYC level for a classic card', () => {
      agent.issueCard({ holderId: 'h1', accountId: 'a1', productType: 'CLASSIC', kycLevel: 'VERIFIE', dailyLimitMinor: 300_000, monthlyLimitMinor: 1_000_000 }).subscribe();
      const req = http.expectOne(`${api}/cards`);
      expect(req.request.body.kycLevel).toBeNull();
      req.flush({ card: cardResponse('CLASSIC') });
    });

    it('deposit() posts cash in MAD and keeps the holder of the account', () => {
      let account: Account | undefined;
      const before: Account = { id: 'a1', holderId: 'h1', type: 'COURANT', number: 'CTI', balanceMinor: 0, reservedMinor: 0, status: 'OUVERT' };
      agent.deposit(before, 50_000, KEY).subscribe((a) => (account = a));

      const req = http.expectOne(`${api}/issuer/accounts/a1/deposits`);
      expect(req.request.headers.get('Idempotency-Key')).toBe(KEY);
      expect(req.request.body).toEqual({ amountMinor: 50_000, currency: 'MAD', label: 'Dépôt en agence' });
      req.flush({ id: 'a1', type: 'CHECKING', status: 'OPEN', balanceMinor: 50_000, holdMinor: 0, availableMinor: 50_000, currency: 'MAD' });

      expect(account?.balanceMinor).toBe(50_000);
      expect(account?.holderId).toBe('h1');
    });
  });
});
