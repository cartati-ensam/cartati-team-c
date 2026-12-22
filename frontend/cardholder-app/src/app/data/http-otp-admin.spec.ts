import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { AuthService } from '../core/auth/auth.service';
import { UserProfile } from '../core/models/auth.model';
import { OtpChallenge } from '../core/models/bank.model';
import { CreatedUser, HttpAdminApi, UserCounts } from './admin/admin.api';
import { HttpClientApi } from './client/client.api';

/** The pending OTP (CFL-84) and the admin user calls (CFL-154), against a fake backend. */
describe('pending OTP and admin user calls', () => {
  const api = 'http://localhost:8080/api';
  let client: HttpClientApi;
  let admin: HttpAdminApi;
  let http: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({ providers: [HttpClientApi, HttpAdminApi, provideHttpClient(), provideHttpClientTesting(),
        { provide: AuthService, useValue: { session: signal({ userId: 'u1' }) } }] });
    client = TestBed.inject(HttpClientApi);
    admin = TestBed.inject(HttpAdminApi);
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  it('pendingOtp() maps a 200 to the challenge, with the merchant id as the merchant', () => {
    let otp: OtpChallenge | null | undefined;
    client.pendingOtp().subscribe((o) => (otp = o));

    http.expectOne({ method: 'GET', url: `${api}/issuer/otp/pending` }).flush({
      transactionId: 'tx-1', code: '123456', amountMinor: 4200, currency: 'MAD',
      merchantId: 'MRC-0001', maskedPan: '497010******1234', expiresAt: '2026-12-22T10:05:00Z'
    });

    expect(otp).toEqual({
      transactionId: 'tx-1', code: '123456', merchantName: 'MRC-0001', amountMinor: 4200,
      maskedPan: '497010******1234', expiresAt: '2026-12-22T10:05:00Z'
    });
  });

  it('pendingOtp() maps a 204 to null', () => {
    let otp: OtpChallenge | null | undefined;
    client.pendingOtp().subscribe((o) => (otp = o));

    http.expectOne(`${api}/issuer/otp/pending`).flush(null, { status: 204, statusText: 'No Content' });

    expect(otp).toBeNull();
  });

  it('counts() reads GET /api/users/stats', () => {
    let counts: UserCounts | undefined;
    admin.counts().subscribe((c) => (counts = c));

    http.expectOne({ method: 'GET', url: `${api}/users/stats` }).flush({ clients: 12, agents: 2, admins: 1, locked: 3 });

    expect(counts).toEqual({ clients: 12, agents: 2, admins: 1, locked: 3 });
  });

  it('users() sends the filters to the server, with the user-service status names', () => {
    admin.users({ q: ' salma ', role: 'CLIENT', status: 'VERROUILLE', page: 1, size: 20 }).subscribe();

    const req = http.expectOne((r) => r.url === `${api}/users`);
    expect(req.request.params.get('q')).toBe('salma');
    expect(req.request.params.get('role')).toBe('CLIENT');
    expect(req.request.params.get('status')).toBe('LOCKED');
    expect(req.request.params.get('page')).toBe('1');
    req.flush({ content: [], totalElements: 0, totalPages: 0, number: 1, size: 20 });
  });

  it('users() sends no filter for ALL and an empty search', () => {
    admin.users({ q: '  ', role: 'ALL', status: 'ALL', page: 0, size: 20 }).subscribe();

    const req = http.expectOne((r) => r.url === `${api}/users`);
    expect(req.request.params.keys().sort()).toEqual(['page', 'size']);
    req.flush({ content: [], totalElements: 0, totalPages: 0, number: 0, size: 20 });
  });

  it('unblock() and resetPassword() call user-service', () => {
    let unblocked: UserProfile | undefined;
    let reset: CreatedUser | undefined;
    admin.unblock('u9').subscribe((u) => (unblocked = u));
    admin.resetPassword('u9').subscribe((r) => (reset = r));

    const user = { id: 'u9', firstName: 'A', lastName: 'B', phoneNumber: '0600000009', role: 'CLIENT',
      status: 'ACTIVE', mustChangePassword: true, createdAt: '2026-12-01T09:00:00Z' } as UserProfile;
    http.expectOne({ method: 'PATCH', url: `${api}/users/u9/unblock` }).flush(user);
    http.expectOne({ method: 'POST', url: `${api}/users/u9/reset-password` }).flush({ user, temporaryPassword: 'Tmp-0000' });

    expect(unblocked?.status).toBe('ACTIVE');
    expect(reset?.temporaryPassword).toBe('Tmp-0000');
  });
});
