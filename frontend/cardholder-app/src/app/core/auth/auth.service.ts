import { Injectable, computed, inject, signal } from '@angular/core';
import { Router } from '@angular/router';
import { Observable, tap } from 'rxjs';
import { AuthApi } from '../../data/auth/auth.api';
import { LoginResponse, Role, Session } from '../models/auth.model';

const STORAGE_KEY = 'cartati.bank.session';

/** Holds the JWT for the browser tab only (sessionStorage), never in localStorage. */
@Injectable({ providedIn: 'root' })
export class AuthService {
  private readonly api = inject(AuthApi);
  private readonly router = inject(Router);
  private readonly sessionSignal = signal<Session | null>(this.restore());

  readonly session = this.sessionSignal.asReadonly();
  readonly isLoggedIn = computed(() => this.sessionSignal() !== null);
  readonly role = computed<Role | null>(() => this.sessionSignal()?.role ?? null);
  /** Shown as a global modal (S-04) when a call answers 401 with an expired token. */
  readonly sessionExpired = signal(false);

  login(phoneNumber: string, password: string): Observable<LoginResponse> {
    return this.api.login({ phoneNumber, password }).pipe(
      tap((res) => this.store({
        token: res.accessToken,
        userId: res.userId,
        role: res.role,
        expiresAt: Date.now() + res.expiresIn * 1000,
        passwordChangeRequired: res.passwordChangeRequired
      }))
    );
  }

  changePassword(currentPassword: string, newPassword: string): Observable<void> {
    return this.api.changePassword({ currentPassword, newPassword }).pipe(
      tap(() => {
        const s = this.sessionSignal();
        if (s) {
          this.store({ ...s, passwordChangeRequired: false });
        }
      })
    );
  }

  logout(): void {
    sessionStorage.removeItem(STORAGE_KEY);
    this.sessionSignal.set(null);
    this.sessionExpired.set(false);
    void this.router.navigate(['/login']);
  }

  expire(): void {
    if (this.sessionSignal()) {
      this.sessionExpired.set(true);
    }
  }

  homeFor(role: Role | null): string {
    return role === 'ADMIN' ? '/admin/utilisateurs' : role === 'AGENT' ? '/agent' : role === 'CLIENT' ? '/accueil' : '/login';
  }

  private store(session: Session): void {
    sessionStorage.setItem(STORAGE_KEY, JSON.stringify(session));
    this.sessionSignal.set(session);
  }

  private restore(): Session | null {
    try {
      const raw = sessionStorage.getItem(STORAGE_KEY);
      const s = raw ? (JSON.parse(raw) as Session) : null;
      return s && s.expiresAt > Date.now() ? s : null;
    } catch {
      return null;
    }
  }
}
