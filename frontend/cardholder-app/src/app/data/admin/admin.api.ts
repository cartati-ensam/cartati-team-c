import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';
import { environment } from '../../../environments/environment';
import { AuthService } from '../../core/auth/auth.service';
import { Role, UserDisplayStatus, UserProfile, displayStatus } from '../../core/models/auth.model';
import { demoTempPassword, yesterdayUtc } from '../../core/format';
import { MockBank } from '../mock-bank';
import { mockDelay, mockError } from '../mock-delay';
import { Page } from '../client/client.api';

export interface UserQuery {
  q: string;
  role: Role | 'ALL';
  status: UserDisplayStatus | 'ALL';
  page: number;
  size: number;
}

export interface NewStaffRequest {
  role: 'AGENT' | 'ADMIN';
  firstName: string;
  lastName: string;
  phoneNumber: string;
  email?: string;
  nationalId: string;
}

export interface CreatedUser { user: UserProfile; temporaryPassword: string }

export interface UserCounts { clients: number; agents: number; admins: number; locked: number }

export type DiscrepancyKind = 'MISSING_AT_CLEARING' | 'MISSING_AT_ISSUER' | 'AMOUNT_MISMATCH';

/** Why the issuer did not debit a capture of the clearing file (CFL-160). */
export type RefusalReason = 'UNKNOWN_PAYMENT' | 'NOT_APPROVED' | 'REVERSED' | 'RELEASED' | 'ABOVE_AUTHORIZED_AMOUNT' | 'OTHER_CURRENCY' | 'OTHER_AMOUNT';

/** An amount is absent on the side where the operation is missing; refusalReason is only there for a refused capture. */
export interface Discrepancy {
  transactionId: string;
  operationId: string;
  type: 'CAPTURE' | 'REFUND';
  kind: DiscrepancyKind;
  clearingAmountMinor?: number;
  issuerAmountMinor?: number;
  refusalReason?: RefusalReason;
  status: 'OPEN' | 'RESOLVED';
}

/** ReconciliationReport of contracts/issuer-service.provides-to.cardholder-app.yaml (CFL-118). */
export interface ReconciliationReport {
  date: string;
  status: 'RUNNING' | 'COMPLETED' | 'FAILED';
  matchedCount: number;
  mismatchCount: number;
  discrepancies: Discrepancy[];
}

/** Admin space (role ADMIN): user-service (platform) and issuer-service, module reconciliation (P7 Mouad). */
export abstract class AdminApi {
  abstract counts(): Observable<UserCounts>;
  abstract users(query: UserQuery): Observable<Page<UserProfile>>;
  abstract user(id: string): Observable<UserProfile>;
  abstract createStaff(request: NewStaffRequest): Observable<CreatedUser>;
  abstract block(id: string): Observable<UserProfile>;
  abstract unblock(id: string): Observable<UserProfile>;
  abstract resetPassword(id: string): Observable<CreatedUser>;
  /** @param date YYYY-MM-DD; 404 when this day is not reconciled */
  abstract reconciliationReport(date: string): Observable<ReconciliationReport>;
}

@Injectable()
export class HttpAdminApi extends AdminApi {
  private readonly http = inject(HttpClient);
  private readonly base = `${environment.gatewayBaseUrl}/api/users`;

  /** Exists (CFL-154): GET /api/users/stats, the same four counters as UserCounts. */
  counts(): Observable<UserCounts> {
    return this.http.get<UserCounts>(`${this.base}/stats`);
  }

  /**
   * Exists (CFL-154): GET /api/users?page&size&q&role&status (ADMIN, paged, sorted by createdAt desc).
   * The filters run on the server, over every page, not only the one on screen.
   */
  users(query: UserQuery): Observable<Page<UserProfile>> {
    let params = new HttpParams().set('page', query.page).set('size', query.size);
    const q = query.q.trim();
    if (q) {
      params = params.set('q', q);
    }
    if (query.role !== 'ALL') {
      params = params.set('role', query.role);
    }
    if (query.status !== 'ALL') {
      params = params.set('status', STATUS_FILTER[query.status]);
    }
    return this.http.get<Page<UserProfile>>(this.base, { params });
  }

  /** Exists: GET /api/users/{id} */
  user(id: string): Observable<UserProfile> {
    return this.http.get<UserProfile>(`${this.base}/${id}`);
  }

  /** Exists: POST /api/users (role AGENT or ADMIN), returns the temporary password once. */
  createStaff(request: NewStaffRequest): Observable<CreatedUser> {
    return this.http.post<CreatedUser>(this.base, { ...request, email: request.email || null });
  }

  /** Exists: PATCH /api/users/{id}/block */
  block(id: string): Observable<UserProfile> {
    return this.http.patch<UserProfile>(`${this.base}/${id}/block`, {});
  }

  /** Exists (CFL-154): PATCH /api/users/{id}/unblock, also unlocks an account locked after 5 failed logins. */
  unblock(id: string): Observable<UserProfile> {
    return this.http.patch<UserProfile>(`${this.base}/${id}/unblock`, {});
  }

  /** Exists (CFL-154): POST /api/users/{id}/reset-password (ADMIN), the temporary password is shown once. */
  resetPassword(id: string): Observable<CreatedUser> {
    return this.http.post<CreatedUser>(`${this.base}/${id}/reset-password`, {});
  }

  /** Exists: GET /api/reconciliation/reports/{date} (issuer-service, CFL-118) */
  reconciliationReport(date: string): Observable<ReconciliationReport> {
    return this.http.get<ReconciliationReport>(`${environment.gatewayBaseUrl}/api/reconciliation/reports/${date}`);
  }
}

/** The status filter of GET /api/users (UserStatusFilter in user-service) for each status shown on screen. */
const STATUS_FILTER: Record<UserDisplayStatus, 'ACTIVE' | 'BLOCKED' | 'LOCKED'> = {
  ACTIF: 'ACTIVE',
  BLOQUE: 'BLOCKED',
  VERROUILLE: 'LOCKED'
};

export function filterUsers(users: UserProfile[], query: Pick<UserQuery, 'q' | 'role' | 'status'>): UserProfile[] {
  const q = query.q.trim().toLowerCase();
  const digits = q.replace(/\D/g, '');
  return users.filter((u) => (query.role === 'ALL' || u.role === query.role)
    && (query.status === 'ALL' || displayStatus(u) === query.status)
    && (!q || `${u.firstName} ${u.lastName}`.toLowerCase().includes(q) || (digits.length >= 3 && u.phoneNumber.includes(digits))));
}

@Injectable()
export class MockAdminApi extends AdminApi {
  private readonly bank = inject(MockBank);
  private readonly auth = inject(AuthService);

  counts(): Observable<UserCounts> {
    const u = this.bank.users;
    return mockDelay({
      clients: u.filter((x) => x.role === 'CLIENT').length,
      agents: u.filter((x) => x.role === 'AGENT').length,
      admins: u.filter((x) => x.role === 'ADMIN').length,
      locked: u.filter((x) => displayStatus(x) === 'VERROUILLE').length
    }, 350);
  }

  users(query: UserQuery): Observable<Page<UserProfile>> {
    const all = filterUsers(this.bank.users, query).map((u) => this.strip(u));
    const start = query.page * query.size;
    return mockDelay({ content: all.slice(start, start + query.size), totalElements: all.length,
      totalPages: Math.max(1, Math.ceil(all.length / query.size)), number: query.page, size: query.size }, 450);
  }

  user(id: string): Observable<UserProfile> {
    const u = this.bank.user(id);
    return u ? mockDelay(this.strip(u), 400) : mockError(404, 'NOT_FOUND', 'Utilisateur introuvable.');
  }

  createStaff(request: NewStaffRequest): Observable<CreatedUser> {
    const phone = request.phoneNumber.replace(/\D/g, '');
    if (this.bank.users.some((u) => u.phoneNumber === phone)) {
      return mockError(409, 'IDEMPOTENCY_CONFLICT', 'Un utilisateur existe déjà avec ce numéro de téléphone.', 800);
    }
    const temporaryPassword = demoTempPassword();
    const me = this.auth.session()?.userId;
    const creator = me ? this.bank.user(me) : undefined;
    const user = this.bank.addUser({ ...request, phoneNumber: phone, email: request.email || undefined, password: temporaryPassword,
      nationalId: request.nationalId.toUpperCase(), createdBy: creator ? `${creator.firstName} ${creator.lastName}` : undefined });
    return mockDelay({ user: this.strip(user), temporaryPassword }, 1000);
  }

  block(id: string): Observable<UserProfile> {
    if (id === this.auth.session()?.userId) {
      return mockError(409, 'INVALID_STATUS_TRANSITION', 'Vous ne pouvez pas bloquer votre propre compte.', 500);
    }
    return this.update(id, (u) => {
      u.status = 'BLOCKED';
      u.lockedAt = undefined;
    });
  }

  unblock(id: string): Observable<UserProfile> {
    return this.update(id, (u) => {
      u.status = 'ACTIVE';
      u.lockedAt = undefined;
      u.failedAttempts = 0;
    });
  }

  resetPassword(id: string): Observable<CreatedUser> {
    const u = this.bank.user(id);
    if (!u) {
      return mockError(404, 'NOT_FOUND', 'Utilisateur introuvable.');
    }
    const temporaryPassword = demoTempPassword();
    u.password = temporaryPassword;
    u.mustChangePassword = true;
    return mockDelay({ user: this.strip(u), temporaryPassword }, 900);
  }

  /** Yesterday: one discrepancy of each kind. The day before: FAILED. Older: all match. Later: no report. */
  reconciliationReport(date: string): Observable<ReconciliationReport> {
    const yesterday = yesterdayUtc();
    if (date > yesterday) {
      return mockError(404, 'NOT_FOUND', 'Aucune réconciliation pour cette date');
    }
    if (date === yesterday) {
      return mockDelay<ReconciliationReport>({ date, status: 'COMPLETED', matchedCount: 128, mismatchCount: 3, discrepancies: [
        { transactionId: '5d1c7a90-0000-4000-8000-000000000001', operationId: '5d1c7a90-0000-4000-8000-000000000001', type: 'CAPTURE', kind: 'AMOUNT_MISMATCH', clearingAmountMinor: 18900, issuerAmountMinor: 18000, refusalReason: 'ABOVE_AUTHORIZED_AMOUNT', status: 'OPEN' },
        { transactionId: '7be20f13-0000-4000-8000-000000000002', operationId: '7be20f13-0000-4000-8000-000000000002', type: 'CAPTURE', kind: 'MISSING_AT_CLEARING', issuerAmountMinor: 4200, status: 'OPEN' },
        { transactionId: '9c44e6d8-0000-4000-8000-000000000003', operationId: '2c1d4e8b-0000-4000-8000-000000000004', type: 'REFUND', kind: 'MISSING_AT_ISSUER', clearingAmountMinor: 7500, status: 'OPEN' }
      ] });
    }
    const failed = date === yesterdayUtc(new Date(Date.now() - 86400000));
    return mockDelay<ReconciliationReport>({ date, status: failed ? 'FAILED' : 'COMPLETED', matchedCount: failed ? 0 : 117, mismatchCount: 0, discrepancies: [] });
  }

  private update(id: string, change: (u: UserProfile) => void): Observable<UserProfile> {
    const u = this.bank.user(id);
    if (!u) {
      return mockError(404, 'NOT_FOUND', 'Utilisateur introuvable.');
    }
    change(u);
    const holder = this.bank.holderOfUser(id);
    if (holder) {
      holder.status = u.status;
      holder.lockedAt = u.lockedAt;
    }
    return mockDelay(this.strip(u), 700);
  }

  private strip(u: UserProfile & { password?: string }): UserProfile {
    const { password: _password, ...profile } = u;
    return profile;
  }
}
