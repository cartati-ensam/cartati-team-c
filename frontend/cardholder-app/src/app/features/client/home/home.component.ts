import { Component, HostListener, OnInit, computed, inject, signal } from '@angular/core';
import { RouterLink } from '@angular/router';
import { IonContent, IonRefresher, IonRefresherContent } from '@ionic/angular/standalone';
import { CurrentUser } from '../../../core/auth/current-user';
import { formatAmount } from '../../../core/format';
import { Operation, OtpChallenge } from '../../../core/models/bank.model';
import { ClientApi } from '../../../data/client/client.api';
import { errorMessage } from '../../../data/missing-endpoint';
import { CardVisualComponent } from '../../../shared/ui/card-visual/card-visual.component';
import { OpRowComponent } from '../../../shared/ui/op-row/op-row.component';
import { ClientStore } from '../client-store';

/** C-01 · Accueil — /accueil. Balance, card carousel with dots, quick actions, last 3 operations, pull-to-refresh. */
@Component({
  selector: 'app-home',
  standalone: true,
  imports: [IonContent, IonRefresher, IonRefresherContent, RouterLink, CardVisualComponent, OpRowComponent],
  templateUrl: './home.component.html',
  styleUrl: './home.component.scss'
})
export class HomeComponent implements OnInit {
  protected readonly store = inject(ClientStore);
  protected readonly user = inject(CurrentUser);
  private readonly api = inject(ClientApi);

  protected readonly idx = signal(0);
  protected readonly ops = signal<Operation[] | null>(null);
  protected readonly opsError = signal<string | null>(null);
  protected readonly otp = signal<OtpChallenge | null>(null);
  protected readonly current = computed(() => this.store.visibleCards()[this.idx()] ?? this.store.visibleCards()[0]);
  protected readonly prepaid = computed(() => this.store.visibleCards().find((c) => c.productType === 'PREPAID'));

  ngOnInit(): void {
    this.user.load();
    this.reload();
  }

  /** Back on the app after paying in another tab or app: the balance has changed meanwhile. */
  @HostListener('document:visibilitychange')
  protected onVisible(): void {
    if (document.visibilityState === 'visible' && !this.store.loading()) {
      this.reload();
    }
  }

  /** Always asks the bank again: a payment made elsewhere changes the balance. The old values stay until the answer. */
  private reload(): void {
    this.store.load(true).subscribe({ next: () => this.loadSide(), error: () => undefined });
  }

  protected units(minor: number): string {
    return formatAmount(minor);
  }

  protected onRail(e: Event): void {
    const el = e.target as HTMLElement;
    const i = Math.round(el.scrollLeft / 304);
    if (i !== this.idx()) {
      this.idx.set(i);
    }
  }

  protected refresh(e: Event): void {
    const done = () => (e.target as HTMLIonRefresherElement).complete();
    this.store.load(true).subscribe({ next: () => { this.loadSide(); done(); }, error: done });
  }

  private loadSide(): void {
    const h = this.store.holder();
    if (!h) {
      return;
    }
    this.api.operations(h.id, { type: 'ALL', page: 0, size: 3 }).subscribe({
      next: (p) => { this.ops.set(p.content); this.opsError.set(null); },
      error: (e) => this.opsError.set(errorMessage(e))
    });
    this.api.pendingOtp().subscribe({ next: (o) => this.otp.set(o), error: () => this.otp.set(null) });
  }
}
