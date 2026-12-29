import { Component, OnInit, computed, inject, input, signal } from '@angular/core';
import { Router, RouterLink } from '@angular/router';
import { formatAmount } from '../../../core/format';
import { CARD_STATUS_META, Card, CardLimits, Operation, PRODUCT_META, effectiveStatus, panFace } from '../../../core/models/bank.model';
import { ClientApi } from '../../../data/client/client.api';
import { errorMessage } from '../../../data/missing-endpoint';
import { cardMeta, cardTag } from '../../../shared/ui/card-visual/card-visual.component';
import { OpRowComponent } from '../../../shared/ui/op-row/op-row.component';
import { ToastService } from '../../../shared/ui/toast.service';
import { ClientStore } from '../client-store';

/**
 * C-03 · Détail carte — /cartes/:id.
 * Flip (600 ms), block switch (spring thumb + veil 420 ms + toast), limits, wallet,
 * two-step opposition sheet with a "définitif" checkbox, last operations of the card.
 * card-service (P6 Soufiane): POST /api/cards/{id}/block | unblock | oppose (exist).
 * CFL-167: link to C-13 « Données de la carte » (number, expiry, CVV behind the e-code).
 */
@Component({
  selector: 'app-card-detail',
  standalone: true,
  imports: [RouterLink, OpRowComponent],
  templateUrl: './card-detail.component.html',
  styleUrl: './card-detail.component.scss'
})
export class CardDetailComponent implements OnInit {
  readonly id = input.required<string>();
  /** ?suspect=1 from C-06 / C-07 "Je ne reconnais pas…". */
  readonly suspect = input<string>();
  private readonly store = inject(ClientStore);
  private readonly api = inject(ClientApi);
  private readonly toast = inject(ToastService);
  private readonly router = inject(Router);

  protected readonly back = signal(false);
  protected readonly busy = signal(false);
  protected readonly sheet = signal(false);
  protected readonly step = signal<1 | 2>(1);
  protected readonly ack = signal(false);
  protected readonly reason = signal('Carte perdue');
  protected readonly limits = signal<CardLimits | null>(null);
  protected readonly ops = signal<Operation[] | null>(null);
  protected readonly opsError = signal<string | null>(null);
  private readonly fetched = signal<Card | null>(null);
  protected readonly notFound = signal(false);

  protected readonly card = computed(() => this.store.card(this.id()) ?? this.fetched());
  protected readonly status = computed(() => { const c = this.card(); return c ? effectiveStatus(c) : 'ACTIVE'; });
  protected readonly meta = computed(() => CARD_STATUS_META[this.status()]);
  protected readonly productCls = computed(() => { const c = this.card(); return c ? PRODUCT_META[c.productType].cls : ''; });
  protected readonly cls = computed(() => `${this.productCls()} ${this.meta().cls}`);
  protected readonly tag = computed(() => { const c = this.card(); return c ? cardTag(c) : ''; });
  protected readonly pan = computed(() => { const c = this.card(); return c ? panFace(c.maskedPan) : ''; });
  protected readonly metaLV = computed(() => { const c = this.card(); return c ? cardMeta(c) : { label: '', value: '' }; });
  protected readonly title = computed(() => { const c = this.card(); return c ? `Carte ${PRODUCT_META[c.productType].label.toLowerCase()}` : 'Carte'; });
  protected readonly canToggle = computed(() => { const c = this.card(); return !!c && (c.status === 'ACTIVE' || c.status === 'BLOCKED') && this.status() !== 'EXPIRED'; });
  protected readonly blockSub = computed(() => {
    const c = this.card();
    if (!c) { return ''; }
    if (c.status === 'OPPOSED') { return 'Indisponible : carte en opposition'; }
    if (this.status() === 'EXPIRED') { return 'Indisponible : carte expirée'; }
    return c.status === 'BLOCKED' ? 'Aucun paiement accepté · réversible' : 'Réversible à tout moment';
  });
  protected readonly accountLabel = computed(() => {
    const c = this.card();
    const acc = this.store.accounts()?.find((a) => a.id === c?.accountId);
    if (!acc) { return c?.productType === 'PREPAID' ? 'Compte prépayé' : 'Compte courant'; }
    return `${acc.type === 'PREPAYE' ? 'Compte prépayé' : 'Compte courant'} · ••• ${acc.number.slice(-4)}`;
  });

  ngOnInit(): void {
    this.store.ensure();
    this.api.card(this.id()).subscribe({
      next: (c) => { this.fetched.set(c); if (this.store.card(c.id)) { this.store.patchCard(c); } },
      error: () => { if (!this.store.card(this.id())) { this.notFound.set(true); } }
    });
    this.api.limits(this.id()).subscribe({ next: (l) => this.limits.set(l), error: () => this.limits.set(null) });
    this.store.load().subscribe({
      next: () => {
        const h = this.store.holder();
        if (!h) { return; }
        this.api.operations(h.id, { type: 'ALL', cardId: this.id(), page: 0, size: 4 }).subscribe({
          next: (p) => this.ops.set(p.content),
          error: (e) => this.opsError.set(errorMessage(e))
        });
      },
      error: () => undefined
    });
  }

  protected units(minor: number): string {
    return formatAmount(minor).replace(/,00$/, '');
  }

  protected pct(used: number, limit: number): number {
    return limit > 0 ? Math.min(100, Math.round((used / limit) * 100)) : 0;
  }

  protected toggleBlock(): void {
    const c = this.card();
    if (!c || this.busy()) { return; }
    const blocking = c.status === 'ACTIVE';
    this.busy.set(true);
    (blocking ? this.api.block(c.id) : this.api.unblock(c.id)).subscribe({
      next: (updated) => { this.apply(updated); this.busy.set(false); this.toast.show(blocking ? 'Carte bloquée' : 'Carte débloquée'); },
      error: (e) => { this.busy.set(false); this.toast.show(errorMessage(e), 'err'); }
    });
  }

  protected wallet(): void {
    const c = this.card();
    if (!c) { return; }
    if (c.walletToken) {
      void this.router.navigate(['/portefeuille']);
      return;
    }
    this.busy.set(true);
    this.api.addToWallet(c.id).subscribe({
      next: (updated) => { this.apply(updated); this.busy.set(false); this.toast.show('Carte ajoutée au portefeuille'); },
      error: (e) => { this.busy.set(false); this.toast.show(errorMessage(e), 'err'); }
    });
  }

  protected openSheet(): void {
    this.step.set(1);
    this.ack.set(false);
    this.sheet.set(true);
  }

  protected closeSheet(): void {
    if (!this.busy()) { this.sheet.set(false); }
  }

  protected oppose(): void {
    const c = this.card();
    if (!c || !this.ack()) { return; }
    this.busy.set(true);
    this.api.oppose(c.id, this.reason()).subscribe({
      next: (updated) => { this.apply(updated); this.busy.set(false); this.sheet.set(false); this.toast.show('Opposition enregistrée'); },
      error: (e) => { this.busy.set(false); this.sheet.set(false); this.toast.show(errorMessage(e), 'err'); }
    });
  }

  private apply(card: Card): void {
    this.fetched.set(card);
    this.store.patchCard(card);
  }
}
