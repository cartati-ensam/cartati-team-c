import { TestBed, fakeAsync, tick } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { UserProfile } from '../core/models/auth.model';
import { AdminApi } from './admin/admin.api';
import { AgentApi } from './agent/agent.api';
import { AuthApi } from './auth/auth.api';
import { ClientApi } from './client/client.api';
import { provideData } from './data.providers';
import { MockBank, luhnDigit } from './mock-bank';

const CLASSIC = 'ca4d1000-0000-4000-8000-000000000001';
const PREPAID = 'ca4d1000-0000-4000-8000-000000000002';
const SALMA_HOLDER = 'b01de000-0000-4000-8000-000000000010';

function luhnValid(pan: string): boolean {
  return luhnDigit(pan.slice(0, -1)) === pan.slice(-1);
}

/** Business rules the mock data must respect, so the screens are tested against realistic answers. */
describe('Mock APIs (team C)', () => {
  let bank: MockBank;
  let errors: { status: number; error: { code: string } }[];

  beforeEach(() => {
    TestBed.configureTestingModule({ providers: [provideRouter([]), provideData(true)] });
    bank = TestBed.inject(MockBank);
    errors = [];
  });

  const fail = (e: { status: number; error: { code: string } }) => errors.push(e);

  it('generates Luhn-valid PANs on the bank BIN 497010 only', () => {
    for (let i = 0; i < 20; i++) {
      const { pan, masked } = bank.newPan();
      expect(pan.length).toBe(16);
      expect(pan.startsWith('497010')).toBeTrue();
      expect(luhnValid(pan)).toBeTrue();
      expect(masked).toMatch(/^497010\*{6}\d{4}$/);
    }
  });

  it('locks a user after 5 failed logins (403 ACCOUNT_BLOCKED)', fakeAsync(() => {
    const api = TestBed.inject(AuthApi);
    const statuses: number[] = [];
    for (let i = 0; i < 5; i++) {
      api.login({ phoneNumber: '0623456701', password: 'wrong' }).subscribe({ error: (e) => statuses.push(e.status) });
      tick(1000);
    }
    expect(statuses).toEqual([401, 401, 401, 401, 403]);
    const user = bank.users.find((u) => u.phoneNumber === '0623456701');
    expect(user?.status).toBe('BLOCKED');
    expect(user?.lockedAt).toBeDefined();
  }));

  it('never returns the password with the profile', fakeAsync(() => {
    let profile: object | undefined;
    TestBed.inject(AuthApi).login({ phoneNumber: '0612345678', password: 'Salma2026ok' }).subscribe();
    tick(1000);
    TestBed.inject(AuthApi).me().subscribe((p) => (profile = p));
    tick(1000);
    expect(profile).toBeDefined();
    expect('password' in (profile as object)).toBeFalse();
  }));

  it('blocks, unblocks and opposes a card; an opposed card cannot be unblocked', fakeAsync(() => {
    const api = TestBed.inject(ClientApi);
    api.block(CLASSIC).subscribe();
    tick(1000);
    expect(bank.card(CLASSIC)?.status).toBe('BLOCKED');
    api.unblock(CLASSIC).subscribe();
    tick(1000);
    expect(bank.card(CLASSIC)?.status).toBe('ACTIVE');
    api.oppose(CLASSIC, 'Carte volée').subscribe();
    tick(1000);
    expect(bank.card(CLASSIC)?.status).toBe('OPPOSED');
    expect(bank.card(CLASSIC)?.walletToken).toBeUndefined();
    api.unblock(CLASSIC).subscribe({ error: fail });
    tick(1000);
    expect(errors[0].status).toBe(409);
    expect(errors[0].error.code).toBe('INVALID_STATUS_TRANSITION');
  }));

  it('rejects limits outside the bank bounds or daily > monthly', fakeAsync(() => {
    const api = TestBed.inject(ClientApi);
    api.updateLimits(CLASSIC, 9_000_000, 10_000_000).subscribe({ error: fail });
    tick(1000);
    api.updateLimits(CLASSIC, 800_000, 500_000).subscribe({ error: fail });
    tick(1000);
    expect(errors.map((e) => e.error.code)).toEqual(['VALIDATION_ERROR', 'VALIDATION_ERROR']);
    api.updateLimits(CLASSIC, 300_000, 1_500_000).subscribe();
    tick(1000);
    expect(bank.limits.get(CLASSIC)?.dailyLimitMinor).toBe(300_000);
  }));

  it('tops up a prepaid card in integer cents and refuses going over the max balance', fakeAsync(() => {
    const api = TestBed.inject(ClientApi);
    const courant = bank.accountsOf(SALMA_HOLDER).find((a) => a.type === 'COURANT')!;
    const before = courant.balanceMinor;
    api.topup(PREPAID, 20_050, courant.id, 'k1').subscribe();
    tick(1000);
    expect(bank.card(PREPAID)?.balanceMinor).toBe(86_000 + 20_050);
    expect(courant.balanceMinor).toBe(before - 20_050);
    api.topup(PREPAID, 500_000, courant.id, 'k2').subscribe({ error: fail });
    tick(1000);
    expect(errors[0].error.code).toBe('MAX_BALANCE_EXCEEDED');
  }));

  it('creates a virtual card once and gives its PAN/CVV only in that answer', fakeAsync(() => {
    const api = TestBed.inject(ClientApi);
    let pan = '';
    api.createVirtual(SALMA_HOLDER, { parentCardId: PREPAID, validity: 'ONCE', maxAmountMinor: 30_000 }, 'k3').subscribe((r) => {
      pan = r.pan;
      expect(r.cvv).toMatch(/^\d{3}$/);
      expect(r.card.maskedPan).toBe(`${pan.slice(0, 6)}******${pan.slice(-4)}`);
      expect(r.card.singleUse).toBeTrue();
      expect(JSON.stringify(r.card)).not.toContain(pan);
    });
    tick(2000);
    expect(luhnValid(pan)).toBeTrue();
  }));

  it('gives the agent a masked PAN only when issuing a card', fakeAsync(() => {
    const api = TestBed.inject(AgentApi);
    const acc = bank.accountsOf(SALMA_HOLDER).find((a) => a.type === 'COURANT')!;
    api.issueCard({ holderId: SALMA_HOLDER, accountId: acc.id, productType: 'CLASSIC', dailyLimitMinor: 500_000, monthlyLimitMinor: 2_000_000 }).subscribe((c) => {
      expect(c.maskedPan).toMatch(/^497010\*{6}\d{4}$/);
      expect(Object.keys(c)).not.toContain('pan');
    });
    tick(2000);
  }));

  it('refuses a duplicate phone number when creating a user', fakeAsync(() => {
    TestBed.inject(AdminApi).createStaff({ role: 'AGENT', firstName: 'A', lastName: 'B', phoneNumber: '06 12 34 56 78', nationalId: 'BE1' }).subscribe({ error: fail });
    tick(1500);
    expect(errors[0].status).toBe(409);
  }));

  it('unlocks a locked user and resets the failed-login counter', fakeAsync(() => {
    const locked = bank.users.find((u) => u.lockedAt)!;
    let u: UserProfile | undefined;
    TestBed.inject(AdminApi).unblock(locked.id).subscribe((x) => (u = x));
    tick(1000);
    expect(u?.status).toBe('ACTIVE');
    expect(u?.failedAttempts).toBe(0);
    expect(u?.lockedAt).toBeUndefined();
  }));
});
