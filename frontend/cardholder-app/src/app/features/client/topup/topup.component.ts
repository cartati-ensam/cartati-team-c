import { Component, OnInit, computed, inject, input, signal } from '@angular/core';
import { Router, RouterLink } from '@angular/router';
import { formatAmount, formatAmountMad, parseAmountToMinor } from '../../../core/format';
import { ClientApi } from '../../../data/client/client.api';
import { errorMessage } from '../../../data/missing-endpoint';
import { CardVisualComponent } from '../../../shared/ui/card-visual/card-visual.component';
import { ToastService } from '../../../shared/ui/toast.service';
import { ClientStore } from '../client-store';

/**
 * C-10 · Recharger (prépayée) — /cartes/:id/recharger.
 * issuer-service (P5 Btissam): MISSING-ENDPOINT ISS-03. Max balance depends on the identification level.
 */
@Component({
  selector: 'app-topup',
  standalone: true,
  imports: [RouterLink, CardVisualComponent],
  templateUrl: './topup.component.html',
  styleUrl: './topup.component.scss'
})
export class TopupComponent implements OnInit {
  readonly id = input.required<string>();
  private readonly store = inject(ClientStore);
  private readonly api = inject(ClientApi);
  private readonly toast = inject(ToastService);
  private readonly router = inject(Router);

  protected readonly chips = ['100', '200', '500'];
  protected readonly amount = signal('200');
  protected readonly sourceId = signal('');
  protected readonly busy = signal(false);
  protected readonly error = signal<string | null>(null);

  protected readonly card = computed(() => this.store.card(this.id()));
  protected readonly account = computed(() => this.store.accounts()?.find((a) => a.id === this.card()?.accountId));
  protected readonly balance = computed(() => this.account()?.balanceMinor ?? this.card()?.balanceMinor ?? 0);
  protected readonly max = computed(() => this.account()?.maxBalanceMinor ?? this.card()?.maxBalanceMinor ?? (this.card()?.kycLevel === 'ANONYME' ? 200000 : 500000));
  protected readonly room = computed(() => Math.max(0, this.max() - this.balance()));
  protected readonly sources = computed(() => (this.store.accounts() ?? []).filter((a) => a.type === 'COURANT'));
  protected readonly source = computed(() => this.sources().find((a) => a.id === this.sourceId()) ?? this.sources()[0]);
  protected readonly amountMinor = computed(() => parseAmountToMinor(this.amount()));
  protected readonly invalid = computed(() => !this.amountMinor());
  protected readonly over = computed(() => (this.amountMinor() ?? 0) > this.room());
  protected readonly noFunds = computed(() => { const s = this.source(); return !!s && (this.amountMinor() ?? 0) > s.balanceMinor - s.reservedMinor; });
  protected readonly canPay = computed(() => !this.invalid() && !this.over() && !this.noFunds() && !!this.source() && this.card()?.status === 'ACTIVE');
  protected readonly curPct = computed(() => Math.min(100, (this.balance() / this.max()) * 100));
  protected readonly addPct = computed(() => Math.min(100 - this.curPct(), ((this.amountMinor() ?? 0) / this.max()) * 100));

  ngOnInit(): void {
    this.store.ensure();
  }

  protected mad(minor: number): string {
    return formatAmountMad(minor);
  }

  protected units(minor: number): string {
    return formatAmount(minor);
  }

  protected onAmt(e: Event): void {
    const el = e.target as HTMLInputElement;
    el.value = el.value.replace(/[^\d,\s]/g, '');
    this.amount.set(el.value);
  }

  protected pay(): void {
    const src = this.source();
    const m = this.amountMinor();
    if (!src || !m || !this.canPay()) {
      return;
    }
    this.busy.set(true);
    this.error.set(null);
    this.api.topup(this.id(), m, src.id).subscribe({
      next: (r) => {
        this.busy.set(false);
        this.store.patchCard(r.card);
        this.store.patchAccount(r.account);
        // the source account changed too: refresh balances in the background
        this.store.load(true).subscribe({ error: () => undefined });
        this.toast.show(`Carte rechargée de ${formatAmountMad(m)}`);
        void this.router.navigate(['/cartes', this.id()]);
      },
      error: (e) => { this.busy.set(false); this.error.set(errorMessage(e)); }
    });
  }
}
