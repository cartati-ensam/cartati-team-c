import { Component, computed, inject, input, signal } from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { Router } from '@angular/router';
import { environment } from '../../../../environments/environment';
import { AuthService } from '../../../core/auth/auth.service';
import { MOCK_ACCOUNTS } from '../../../data/mock-bank';

/**
 * S-01 · Connexion (bank branding, desktop), S-01M (mobile layout, same component under 760 px)
 * and S-03 · Compte verrouillé (locked state).
 * user-service: POST /api/auth/login → 401 INVALID_CREDENTIALS, 403 ACCOUNT_BLOCKED after 5 failures.
 */
@Component({
  selector: 'app-login',
  standalone: true,
  templateUrl: './login.component.html',
  styleUrl: './login.component.scss'
})
export class LoginComponent {
  readonly returnUrl = input<string>();
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);
  protected readonly useMocks = environment.useMocks;
  protected readonly accounts = MOCK_ACCOUNTS;

  protected readonly phone = signal('');
  protected readonly pw = signal('');
  protected readonly eye = signal(false);
  protected readonly tried = signal(false);
  protected readonly fails = signal(0);
  protected readonly loading = signal(false);
  protected readonly locked = signal(false);
  protected readonly otherError = signal<string | null>(null);

  private readonly phoneOk = computed(() => /^0[5-7]\d{8}$/.test(this.phone().replace(/\D/g, '')));
  protected readonly phoneErr = computed(() => this.tried() && !this.phoneOk());
  protected readonly credErr = computed(() => this.fails() > 0 && !this.locked());

  protected fill(phone: string, password: string): void {
    this.phone.set(phone);
    this.pw.set(password);
    this.locked.set(false);
    this.fails.set(0);
    this.otherError.set(null);
  }

  protected submit(e: Event): void {
    e.preventDefault();
    this.tried.set(true);
    if (!this.phoneOk() || !this.pw() || this.loading()) {
      return;
    }
    this.loading.set(true);
    this.otherError.set(null);
    this.auth.login(this.phone().replace(/\D/g, ''), this.pw()).subscribe({
      next: (res) => {
        this.loading.set(false);
        this.pw.set('');
        const target = res.passwordChangeRequired ? '/premiere-connexion' : (this.returnUrl() || this.auth.homeFor(res.role));
        void this.router.navigateByUrl(target);
      },
      error: (err: HttpErrorResponse) => {
        this.loading.set(false);
        const code = (err.error as { code?: string } | null)?.code;
        if (err.status === 403 || code === 'ACCOUNT_BLOCKED') {
          this.locked.set(true);
        } else if (err.status === 401) {
          this.fails.update((n) => Math.min(4, n + 1));
        } else {
          this.otherError.set('Service de connexion indisponible. Réessayez dans un instant.');
        }
      }
    });
  }
}
