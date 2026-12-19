import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed, fakeAsync } from '@angular/core/testing';
import { firstValueFrom } from 'rxjs';
import { signal } from '@angular/core';
import { AuthService } from '../core/auth/auth.service';
import { Card, WalletQr } from '../core/models/bank.model';
import { HttpClientApi } from './client/client.api';
import { WalletKeys, cryptogram, newDeviceId } from './client/wallet-keys';

/** CFL-133: the mobile wallet against a fake card-service, and the cryptogram rule of fraud-service. */
describe('wallet (CFL-133)', () => {
  const api = 'http://localhost:8080/api';
  const TOKEN = 'Abc_def-0123456789Abc_def-0123456789Abc_def';
  let client: HttpClientApi;
  let keys: WalletKeys;
  let http: HttpTestingController;

  const card = (extra: Partial<Card> = {}) => ({ id: 'c1', holderId: 'h1', productType: 'CLASSIC', maskedPan: '497010******1234',
    expiryMonth: 12, expiryYear: 2029, status: 'ACTIVE', accountId: 'a1', createdAt: '2026-12-01T09:00:00Z', ...extra });

  beforeEach(() => {
    localStorage.removeItem('cartati.wallet.u1');
    TestBed.configureTestingModule({
      providers: [HttpClientApi, provideHttpClient(), provideHttpClientTesting(),
        { provide: AuthService, useValue: { session: signal({ userId: 'u1' }) } }]
    });
    client = TestBed.inject(HttpClientApi);
    keys = TestBed.inject(WalletKeys);
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => { http.verify(); localStorage.removeItem('cartati.wallet.u1'); });

  it('the cryptogram follows the fraud-service rule: HMAC-SHA256(deviceId, token + ":" + nonce), lowercase hex', async () => {
    // Expected value computed outside the app (Python hmac), the same way fraud-service CryptogramVerifier does.
    expect(await cryptogram('device-secret', TOKEN, '0b9f5a0e-3c1d-4d6e-9f3a-2b7c8d9e0f11'))
      .toBe('1c3e0b840ad28655d9a0e257cb8070f4ae5b624a2c588cd39b98d7e966688a3e');
  });

  it('a device id is 43 random base64url characters', () => {
    const a = newDeviceId();
    expect(a).toMatch(/^[A-Za-z0-9_-]{43}$/);
    expect(newDeviceId()).not.toBe(a);
  });

  it('addToWallet() sends a new device id, keeps the token on the phone and marks the card', fakeAsync(() => {
    let added: Card | undefined;
    client.addToWallet('c1').subscribe((c) => (added = c));

    const req = http.expectOne(`${api}/cards/c1/wallet`);
    expect(req.request.method).toBe('POST');
    const deviceId = req.request.body.deviceId as string;
    expect(deviceId).toMatch(/^[A-Za-z0-9_-]{43}$/);
    req.flush({ cardId: 'c1', maskedPan: '497010******1234', token: TOKEN, expiresAt: '2027-12-19T10:00:00Z' }, { status: 201, statusText: 'Created' });
    http.expectOne(`${api}/cards/c1`).flush(card());

    expect(added?.walletToken).toBe(TOKEN);
    expect(keys.get('c1')).toEqual({ token: TOKEN, deviceId, expiresAt: '2027-12-19T10:00:00Z' });
  }));

  it('walletQr() builds CTI2.<token>.<nonce>.<cryptogram> with a new nonce each time, without any call', async () => {
    keys.put('c1', { token: TOKEN, deviceId: 'device-secret-0123456789-0123456789', expiresAt: '2027-12-19T10:00:00Z' });
    const first: WalletQr | undefined = await firstValueFrom(client.walletQr('c1'));
    const second: WalletQr | undefined = await firstValueFrom(client.walletQr('c1'));

    const parts = first!.payload.split('.');
    expect(parts.length).toBe(4);
    expect(parts[0]).toBe('CTI2');
    expect(parts[1]).toBe(TOKEN);
    expect(parts[2]).toMatch(/^[0-9a-f-]{36}$/);
    expect(parts[3]).toMatch(/^[0-9a-f]{64}$/);
    expect(first!.payload).not.toContain('device-secret');
    expect(second!.payload.split('.')[2]).not.toBe(parts[2]);
  });

  it('walletQr() explains when this phone has no key for the card', () => {
    let message = '';
    client.walletQr('c9').subscribe({ error: (e: Error) => (message = e.message) });
    expect(message).toContain("n'est pas dans le portefeuille");
  });

  it('removeFromWallet() revokes on card-service and forgets the keys', () => {
    keys.put('c1', { token: TOKEN, deviceId: 'd', expiresAt: '2027-12-19T10:00:00Z' });
    let after: Card | undefined;
    client.removeFromWallet('c1').subscribe((c) => (after = c));

    const req = http.expectOne(`${api}/cards/c1/wallet`);
    expect(req.request.method).toBe('DELETE');
    req.flush(null, { status: 204, statusText: 'No Content' });
    http.expectOne(`${api}/cards/c1`).flush(card());

    expect(keys.get('c1')).toBeNull();
    expect(after?.walletToken).toBeUndefined();
  });

  it('an opposed card is never shown in the wallet', () => {
    keys.put('c1', { token: TOKEN, deviceId: 'd', expiresAt: '2027-12-19T10:00:00Z' });
    let cards: Card[] = [];
    client.cards('h1').subscribe((c) => (cards = c));
    http.expectOne(`${api}/cardholders/h1/cards`).flush([card({ status: 'OPPOSED' }), card({ id: 'c2' })]);
    expect(cards.map((c) => c.walletToken)).toEqual([undefined, undefined]);
  });
});
