import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { AuthService } from '../../core/auth/auth.service';
import { Account, Cardholder } from '../../core/models/bank.model';
import { HttpClientApi } from './client.api';

/** CFL-76: the real calls behind the home screen (who am I, my accounts and balance), against a fake backend. */
describe('HttpClientApi (CFL-76: cardholder and balance)', () => {
  const api = 'http://localhost:8080/api';
  let client: HttpClientApi;
  let http: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({ providers: [HttpClientApi, provideHttpClient(), provideHttpClientTesting(),
        { provide: AuthService, useValue: { session: signal({ userId: 'u1' }) } }] });
    client = TestBed.inject(HttpClientApi);
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  it('me() joins the card-service cardholder and the user-service person', () => {
    let holder: Cardholder | undefined;
    client.me().subscribe((h) => (holder = h));

    http.expectOne(`${api}/cardholders/me`).flush({ id: 'h1', userId: 'u1', createdAt: '2026-12-01T09:00:00Z' });
    http.expectOne(`${api}/users/me`).flush({
      id: 'u1', firstName: 'Salma', lastName: 'Bennani', phoneNumber: '0612345678', role: 'CLIENT',
      status: 'ACTIVE', mustChangePassword: false, createdAt: '2026-12-01T09:00:00Z'
    });

    expect(holder?.id).toBe('h1');
    expect(holder?.firstName).toBe('Salma');
    expect(holder?.phoneNumber).toBe('0612345678');
  });

  it('accounts() reads the balance of each account of the holder cards, once per account', () => {
    let accounts: Account[] = [];
    client.accounts('h1').subscribe((a) => (accounts = a));

    http.expectOne(`${api}/cardholders/h1/cards`).flush([
      { id: 'c1', accountId: 'a1' }, { id: 'c2', accountId: 'a1' }, { id: 'c3', accountId: 'a2' }
    ]);
    http.expectOne(`${api}/issuer/accounts/a1`).flush({
      id: 'a1', type: 'CHECKING', balanceMinor: 1_000_000, holdMinor: 45_000, availableMinor: 955_000, currency: 'MAD'
    });
    http.expectOne(`${api}/issuer/accounts/a2`).flush({
      id: 'a2', type: 'PREPAID', balanceMinor: 86_000, holdMinor: 0, availableMinor: 86_000, currency: 'MAD'
    });

    expect(accounts.length).toBe(2);
    expect(accounts[0].type).toBe('COURANT');
    expect(accounts[0].balanceMinor).toBe(1_000_000);
    expect(accounts[0].reservedMinor).toBe(45_000);
    expect(accounts[1].type).toBe('PREPAYE');
  });

  it('accounts() of a holder without cards needs no issuer call', () => {
    let accounts: Account[] | undefined;
    client.accounts('h2').subscribe((a) => (accounts = a));
    http.expectOne(`${api}/cardholders/h2/cards`).flush([]);
    expect(accounts).toEqual([]);
  });
});
