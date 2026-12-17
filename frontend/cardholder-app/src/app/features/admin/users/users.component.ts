import { Component, OnDestroy, OnInit, inject, signal } from '@angular/core';
import { Router, RouterLink } from '@angular/router';
import { Subject, debounceTime } from 'rxjs';
import { relativeDate } from '../../../core/format';
import { Role, USER_STATUS_META, UserDisplayStatus, UserProfile, displayStatus, formatPhone, fullName } from '../../../core/models/auth.model';
import { AdminApi, UserCounts } from '../../../data/admin/admin.api';
import { Page } from '../../../data/client/client.api';
import { errorMessage } from '../../../data/missing-endpoint';
import { BoTopbarComponent } from '../../../shared/ui/bo-topbar/bo-topbar.component';

const SIZE = 12;

/** D-01 · Utilisateurs — /admin/utilisateurs. user-service: GET /api/users (exists, paged); filters and last login: USR-04. */
@Component({
  selector: 'app-users',
  standalone: true,
  imports: [RouterLink, BoTopbarComponent],
  templateUrl: './users.component.html',
  styleUrl: './users.component.scss'
})
export class UsersComponent implements OnInit, OnDestroy {
  private readonly api = inject(AdminApi);
  private readonly router = inject(Router);
  protected readonly roles: { key: Role | 'ALL'; label: string }[] = [{ key: 'ALL', label: 'Tous' }, { key: 'ADMIN', label: 'Admin' }, { key: 'AGENT', label: 'Agent' }, { key: 'CLIENT', label: 'Client' }];
  protected readonly statuses: { key: UserDisplayStatus | 'ALL'; label: string }[] = [{ key: 'ALL', label: 'Tous' }, { key: 'ACTIF', label: 'Actif' }, { key: 'BLOQUE', label: 'Bloqué' }, { key: 'VERROUILLE', label: 'Verrouillé' }];
  protected readonly q = signal('');
  protected readonly role = signal<Role | 'ALL'>('ALL');
  protected readonly status = signal<UserDisplayStatus | 'ALL'>('ALL');
  protected readonly page = signal<Page<UserProfile> | null>(null);
  protected readonly counts = signal<UserCounts | null>(null);
  protected readonly countsError = signal<string | null>(null);
  protected readonly loading = signal(false);
  protected readonly error = signal<string | null>(null);
  private readonly q$ = new Subject<void>();

  ngOnInit(): void {
    this.api.counts().subscribe({ next: (c) => this.counts.set(c), error: (e) => this.countsError.set(errorMessage(e)) });
    this.q$.pipe(debounceTime(250)).subscribe(() => this.go(0));
    this.go(0);
  }

  ngOnDestroy(): void {
    this.q$.complete();
  }

  protected onQ(v: string): void { this.q.set(v); this.q$.next(); }
  protected setRole(r: Role | 'ALL'): void { this.role.set(r); this.go(0); }
  protected setStatus(s: UserDisplayStatus | 'ALL'): void { this.status.set(s); this.go(0); }

  protected go(n: number): void {
    this.loading.set(true);
    this.error.set(null);
    this.api.users({ q: this.q(), role: this.role(), status: this.status(), page: n, size: SIZE }).subscribe({
      next: (p) => { this.page.set(p); this.loading.set(false); },
      error: (e) => { this.loading.set(false); this.page.set(null); this.error.set(errorMessage(e)); }
    });
  }

  protected open(u: UserProfile): void { void this.router.navigate(['/admin/utilisateurs', u.id]); }
  protected name(u: UserProfile): string { return fullName(u); }
  protected phone(u: UserProfile): string { return formatPhone(u.phoneNumber); }
  protected st(u: UserProfile) { return USER_STATUS_META[displayStatus(u)]; }
  protected rel(iso: string): string { return relativeDate(iso).toLowerCase(); }
}
