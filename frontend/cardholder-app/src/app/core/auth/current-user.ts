import { Injectable, computed, effect, inject, signal } from '@angular/core';
import { AuthApi } from '../../data/auth/auth.api';
import { UserProfile, fullName, initials } from '../models/auth.model';
import { AuthService } from './auth.service';

/** The profile of the logged-in user (GET /api/users/me), loaded once per session. */
@Injectable({ providedIn: 'root' })
export class CurrentUser {
  private readonly api = inject(AuthApi);
  private readonly auth = inject(AuthService);
  readonly profile = signal<UserProfile | null>(null);
  readonly name = computed(() => { const p = this.profile(); return p ? fullName(p) : ''; });
  readonly firstName = computed(() => this.profile()?.firstName ?? '');
  readonly initials = computed(() => initials(this.name()));
  private loadedFor: string | null = null;

  constructor() {
    effect(() => {
      const s = this.auth.session();
      if (!s) {
        this.loadedFor = null;
        this.profile.set(null);
      }
    }, { allowSignalWrites: true });
  }

  load(): void {
    const userId = this.auth.session()?.userId ?? null;
    if (!userId || this.loadedFor === userId) {
      return;
    }
    this.loadedFor = userId;
    this.api.me().subscribe({ next: (p) => this.profile.set(p), error: () => (this.loadedFor = null) });
  }
}
