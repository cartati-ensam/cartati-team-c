import { Component, OnDestroy, OnInit, inject, signal } from '@angular/core';
import { Router, RouterLink } from '@angular/router';
import { Subject, debounceTime, distinctUntilChanged, switchMap, of, catchError } from 'rxjs';
import { CurrentUser } from '../../../core/auth/current-user';
import { formatPhone, initials } from '../../../core/models/auth.model';
import { AgentApi, AgentStats, ClientRow } from '../../../data/agent/agent.api';
import { errorMessage } from '../../../data/missing-endpoint';
import { BoTopbarComponent } from '../../../shared/ui/bo-topbar/bo-topbar.component';
import { holderStatus } from '../holder-status';

/** G-01 · Tableau de bord agent — /agent. Live client search, KPIs, recent clients. card-service: GET /api/cardholders + /stats (CFL-155). */
@Component({
  selector: 'app-agent-dashboard',
  standalone: true,
  imports: [RouterLink, BoTopbarComponent],
  templateUrl: './agent-dashboard.component.html',
  styleUrl: './agent-dashboard.component.scss'
})
export class AgentDashboardComponent implements OnInit, OnDestroy {
  private readonly api = inject(AgentApi);
  private readonly router = inject(Router);
  protected readonly user = inject(CurrentUser);
  protected readonly q = signal('');
  protected readonly results = signal<ClientRow[]>([]);
  protected readonly searching = signal(false);
  protected readonly searchError = signal<string | null>(null);
  protected readonly stats = signal<AgentStats | null>(null);
  protected readonly statsError = signal<string | null>(null);
  protected readonly recent = signal<ClientRow[]>([]);
  protected readonly recentError = signal<string | null>(null);
  private readonly query$ = new Subject<string>();

  ngOnInit(): void {
    this.api.stats().subscribe({ next: (s) => this.stats.set(s), error: (e) => this.statsError.set(errorMessage(e)) });
    this.api.recentClients().subscribe({ next: (r) => this.recent.set(r), error: (e) => this.recentError.set(errorMessage(e)) });
    this.query$.pipe(
      debounceTime(250),
      distinctUntilChanged(),
      switchMap((q) => {
        if (!q.trim()) {
          return of(null);
        }
        this.searching.set(true);
        return this.api.search(q, 'ALL', 0, 6).pipe(catchError((e) => { this.searchError.set(errorMessage(e)); return of(null); }));
      })
    ).subscribe((p) => {
      this.searching.set(false);
      if (p) {
        this.searchError.set(null);
        this.results.set(p.content);
      } else {
        this.results.set([]);
      }
    });
  }

  ngOnDestroy(): void {
    this.query$.complete();
  }

  protected onQ(v: string): void {
    this.q.set(v);
    this.query$.next(v);
  }

  protected openFirst(): void {
    const r = this.results()[0];
    if (r) {
      this.open(r);
    }
  }

  protected open(r: ClientRow): void {
    void this.router.navigate(['/agent/clients', r.holder.id]);
  }

  protected st(r: ClientRow) {
    return holderStatus(r.holder);
  }

  protected phone(r: ClientRow): string {
    return formatPhone(r.holder.phoneNumber);
  }

  protected ini(r: ClientRow): string {
    return initials(`${r.holder.firstName} ${r.holder.lastName}`);
  }
}
