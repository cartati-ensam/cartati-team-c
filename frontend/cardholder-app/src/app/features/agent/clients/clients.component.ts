import { Component, OnDestroy, OnInit, computed, inject, signal } from '@angular/core';
import { Router, RouterLink } from '@angular/router';
import { Subject, debounceTime } from 'rxjs';
import { formatDate } from '../../../core/format';
import { displayStatus, formatPhone, initials } from '../../../core/models/auth.model';
import { AgentApi, ClientRow } from '../../../data/agent/agent.api';
import { Page } from '../../../data/client/client.api';
import { errorMessage } from '../../../data/missing-endpoint';
import { BoTopbarComponent } from '../../../shared/ui/bo-topbar/bo-topbar.component';
import { holderStatus } from '../holder-status';

type Filter = 'ALL' | 'ACTIF' | 'BLOQUE' | 'VERROUILLE';
const SIZE = 10;

/** G-02 · Clients — /agent/clients. Table with status chips, search, pagination. card-service: GET /api/cardholders (CFL-155). */
@Component({
  selector: 'app-clients',
  standalone: true,
  imports: [RouterLink, BoTopbarComponent],
  templateUrl: './clients.component.html',
  styleUrl: './clients.component.scss'
})
export class ClientsComponent implements OnInit, OnDestroy {
  private readonly api = inject(AgentApi);
  private readonly router = inject(Router);
  protected readonly chips: { key: Filter; label: string }[] = [
    { key: 'ALL', label: 'Tous' }, { key: 'ACTIF', label: 'Actifs' }, { key: 'BLOQUE', label: 'Bloqués' }, { key: 'VERROUILLE', label: 'Verrouillés' }
  ];
  protected readonly q = signal('');
  protected readonly filter = signal<Filter>('ALL');
  protected readonly page = signal<Page<ClientRow> | null>(null);
  protected readonly loading = signal(false);
  protected readonly error = signal<string | null>(null);
  private readonly q$ = new Subject<string>();

  /** The API filters ACTIVE/BLOCKED; "Verrouillé" vs "Bloqué" is told apart here (lockedAt). */
  protected readonly rows = computed(() => {
    const f = this.filter();
    return (this.page()?.content ?? []).filter((r) => f === 'ALL' || displayStatus(r.holder) === f);
  });
  protected readonly total = computed(() => this.page()?.totalElements ?? 0);
  protected readonly pages = computed(() => {
    const p = this.page();
    if (!p) { return []; }
    const n = p.totalPages;
    const cur = p.number;
    const out: number[] = [];
    for (let i = 0; i < n; i++) {
      if (i === 0 || i === n - 1 || Math.abs(i - cur) <= 1) { out.push(i); }
      else if (out[out.length - 1] !== -1) { out.push(-1); }
    }
    return out;
  });

  ngOnInit(): void {
    this.q$.pipe(debounceTime(250)).subscribe(() => this.go(0));
    this.go(0);
  }

  ngOnDestroy(): void {
    this.q$.complete();
  }

  protected onQ(v: string): void {
    this.q.set(v);
    this.q$.next(v);
  }

  protected setFilter(f: Filter): void {
    this.filter.set(f);
    this.go(0);
  }

  protected go(n: number): void {
    const f = this.filter();
    this.loading.set(true);
    this.error.set(null);
    this.api.search(this.q(), f === 'ALL' ? 'ALL' : f === 'ACTIF' ? 'ACTIVE' : 'BLOCKED', n, SIZE).subscribe({
      next: (p) => { this.page.set(p); this.loading.set(false); },
      error: (e) => { this.loading.set(false); this.page.set(null); this.error.set(errorMessage(e)); }
    });
  }

  protected open(r: ClientRow): void {
    void this.router.navigate(['/agent/clients', r.holder.id]);
  }

  protected st(r: ClientRow) { return holderStatus(r.holder); }
  protected phone(r: ClientRow): string { return formatPhone(r.holder.phoneNumber); }
  protected ini(r: ClientRow): string { return initials(`${r.holder.firstName} ${r.holder.lastName}`); }
  protected day(iso: string): string { return formatDate(iso, 'day'); }
}
