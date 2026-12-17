import { Component, computed, inject, signal } from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { Router } from '@angular/router';
import { AuthService } from '../../../core/auth/auth.service';

/**
 * Password rules of user-service (ChangePasswordRequest): 10 characters minimum, one lowercase,
 * one uppercase, one digit. The design asked for 8 + a special character: the backend wins.
 */
export const PASSWORD_RULES: { label: string; test: (pw: string, current: string) => boolean }[] = [
  { label: '10 caractères minimum', test: (pw) => pw.length >= 10 },
  { label: 'Une minuscule', test: (pw) => /[a-z]/.test(pw) },
  { label: 'Une majuscule', test: (pw) => /[A-Z]/.test(pw) },
  { label: 'Un chiffre', test: (pw) => /\d/.test(pw) },
  { label: 'Différent du provisoire', test: (pw, current) => pw.length > 0 && pw !== current }
];

/** S-02 · Première connexion — /premiere-connexion. POST /api/auth/change-password (exists). */
@Component({
  selector: 'app-first-login',
  standalone: true,
  templateUrl: './first-login.component.html',
  styleUrl: './first-login.component.scss'
})
export class FirstLoginComponent {
  protected readonly auth = inject(AuthService);
  private readonly router = inject(Router);
  protected readonly current = signal('');
  protected readonly pw = signal('');
  protected readonly confirm = signal('');
  protected readonly eye = signal(false);
  protected readonly saving = signal(false);
  protected readonly error = signal<string | null>(null);

  protected readonly checks = computed(() => PASSWORD_RULES.map((r) => ({ label: r.label, ok: r.test(this.pw(), this.current()) })));
  private readonly passed = computed(() => this.checks().filter((c) => c.ok).length);
  private readonly level = computed(() => { const n = this.passed(); return n <= 2 ? 1 : n === 3 ? 2 : n === 4 ? 3 : 4; });
  protected readonly color = computed(() => ['#B91C1C', '#B45309', '#92400E', '#15803D'][this.level() - 1]);
  protected readonly strength = computed(() => ['faible', 'moyenne', 'bonne', 'excellente'][this.level() - 1]);
  protected readonly bars = computed(() => [1, 2, 3, 4].map((i) => (i <= this.level() ? this.color() : 'rgba(18,26,51,.12)')));
  protected readonly mismatch = computed(() => this.confirm().length > 0 && this.confirm() !== this.pw());
  protected readonly valid = computed(() => this.current().length > 0 && this.passed() === PASSWORD_RULES.length && this.confirm() === this.pw());

  protected save(e: Event): void {
    e.preventDefault();
    if (!this.valid() || this.saving()) {
      return;
    }
    this.saving.set(true);
    this.error.set(null);
    this.auth.changePassword(this.current(), this.pw()).subscribe({
      next: () => {
        this.saving.set(false);
        void this.router.navigateByUrl(this.auth.homeFor(this.auth.role()));
      },
      error: (err: HttpErrorResponse) => {
        this.saving.set(false);
        this.error.set(err.status === 401 || err.status === 400 ? 'Mot de passe provisoire incorrect ou nouveau mot de passe refusé.' : 'Enregistrement impossible. Réessayez.');
      }
    });
  }
}
