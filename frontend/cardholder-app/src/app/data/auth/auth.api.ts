import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';
import { environment } from '../../../environments/environment';
import { ChangePasswordRequest, LoginRequest, LoginResponse, UserProfile } from '../../core/models/auth.model';
import { MockBank } from '../mock-bank';
import { mockDelay, mockError } from '../mock-delay';

/** user-service (platform, P7 Mouad): authentication. */
export abstract class AuthApi {
  abstract login(request: LoginRequest): Observable<LoginResponse>;
  abstract changePassword(request: ChangePasswordRequest): Observable<void>;
  abstract me(): Observable<UserProfile>;
}

/** Real calls: POST /api/auth/login, POST /api/auth/change-password, GET /api/users/me (all exist). */
@Injectable()
export class HttpAuthApi extends AuthApi {
  private readonly http = inject(HttpClient);
  private readonly base = environment.gatewayBaseUrl;

  login(request: LoginRequest): Observable<LoginResponse> {
    return this.http.post<LoginResponse>(`${this.base}/api/auth/login`, request);
  }

  changePassword(request: ChangePasswordRequest): Observable<void> {
    return this.http.post<void>(`${this.base}/api/auth/change-password`, request);
  }

  me(): Observable<UserProfile> {
    return this.http.get<UserProfile>(`${this.base}/api/users/me`);
  }
}

/** Mock: 5 failures -> 403 ACCOUNT_BLOCKED (user-service rule), temporary password -> passwordChangeRequired. */
@Injectable()
export class MockAuthApi extends AuthApi {
  private readonly bank = inject(MockBank);
  private currentUserId: string | null = null;

  login(request: LoginRequest): Observable<LoginResponse> {
    const phone = request.phoneNumber.replace(/\D/g, '');
    const user = this.bank.users.find((u) => u.phoneNumber === phone);
    if (user && user.status === 'BLOCKED') {
      return mockError(403, 'ACCOUNT_BLOCKED', 'Compte bloqué. Contactez votre agent bancaire.', 700);
    }
    if (!user || user.password !== request.password) {
      if (user) {
        user.failedAttempts = (user.failedAttempts ?? 0) + 1;
        if (user.failedAttempts >= 5) {
          user.status = 'BLOCKED';
          user.lockedAt = new Date().toISOString();
          return mockError(403, 'ACCOUNT_BLOCKED', 'Compte bloqué après 5 tentatives échouées.', 700);
        }
      }
      return mockError(401, 'INVALID_CREDENTIALS', 'Téléphone ou mot de passe incorrect.', 700);
    }
    user.failedAttempts = 0;
    user.lastLoginAt = new Date().toISOString();
    this.currentUserId = user.id;
    return mockDelay<LoginResponse>({
      accessToken: `mock.${user.role.toLowerCase()}.token`,
      tokenType: 'Bearer',
      expiresIn: 3600,
      userId: user.id,
      role: user.role,
      passwordChangeRequired: user.mustChangePassword
    }, 700);
  }

  changePassword(request: ChangePasswordRequest): Observable<void> {
    const user = this.currentUserId ? this.bank.user(this.currentUserId) : undefined;
    if (user && user.password !== request.currentPassword) {
      return mockError(400, 'VALIDATION_ERROR', 'Mot de passe actuel incorrect.', 600);
    }
    if (user) {
      user.password = request.newPassword;
      user.mustChangePassword = false;
    }
    return mockDelay<void>(undefined, 600);
  }

  me(): Observable<UserProfile> {
    const stored = sessionStorage.getItem('cartati.bank.session');
    const userId = this.currentUserId ?? (stored ? (JSON.parse(stored) as { userId: string }).userId : null);
    const user = userId ? this.bank.user(userId) : undefined;
    if (!user) {
      return mockError(401, 'UNAUTHENTICATED', 'Session absente.');
    }
    // Never hand the password to the screens.
    const { password: _password, ...profile } = user;
    return mockDelay(profile as UserProfile);
  }
}
