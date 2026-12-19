import { Component, Injectable, OnInit, computed, inject, signal } from '@angular/core';
import { Router, RouterLink } from '@angular/router';
import { formatAmount, formatAmountMad, parseAmountToMinor, uuid } from '../../../core/format';
import { VirtualCardRequest, VirtualCardReveal } from '../../../core/models/bank.model';
import { ClientApi } from '../../../data/client/client.api';
import { errorMessage } from '../../../data/missing-endpoint';
import { ClientStore } from '../client-store';

/**
 * Hands the one-time reveal from C-08 to C-09 in memory only (never in the URL or storage).
 * C-09 takes it once: a reload or a second visit finds nothing.
 */
@Injectable({ providedIn: 'root' })
export class RevealHandoff {
  private value: VirtualCardReveal | null = null;

  put(v: VirtualCardReveal): void {
    this.value = v;
  }

  take(): VirtualCardReveal | null {
    const v = this.value;
    this.value = null;
    return v;
  }
}

type Validity = VirtualCardRequest['validity'];
/** card-service CreateVirtualCardRequest.merchantId. */
const MERCHANT_ID = /^[A-Za-z0-9_-]{1,64}$/;
const CLOCK = 'M12 7v5l3 2M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18';

/**
 * C-08 · Créer une carte virtuelle — /cartes/virtuelle/nouvelle.
 * Stepper: validity, max amount, one merchant (its code), summary → C-09. card-service POST /api/cards/virtual (CFL-126).
 */
@Component({
  selector: 'app-virtual-new',
  standalone: true,
  imports: [RouterLink],
  templateUrl: './virtual-new.component.html',
  styleUrl: './virtual-new.component.scss'
})
export class VirtualNewComponent implements OnInit {
  private readonly api = inject(ClientApi);
  private readonly store = inject(ClientStore);
  private readonly router = inject(Router);
  private readonly handoff = inject(RevealHandoff);

  protected readonly stepNames = ['Validité', 'Montant', 'Commerçant', 'Confirmation'];
  protected readonly chips = ['100,00', '300,00', '500,00', '1 000,00'];
  protected readonly step = signal(1);
  protected readonly dir = signal(1);
  protected readonly validity = signal<Validity>('H6');
  protected readonly amount = signal('300,00');
  protected readonly one = signal(false);
  protected readonly merchant = signal('');
  protected readonly creating = signal(false);
  protected readonly error = signal<string | null>(null);
  /**
   * One key per card: a retry of the same request reuses it, so a lost answer cannot create a second card.
   * Other data → a new key (card-service answers 409 IDEMPOTENCY_KEY_REUSED to a key reused for other data).
   */
  private idempotencyKey = uuid();
  private keyFor = '';

  /** The physical card the virtual card hangs off: the first active non-virtual card of the holder. */
  protected readonly parent = computed(() => this.store.activeCards().find((c) => c.productType !== 'VIRTUAL') ?? null);
  protected readonly merchantErr = computed(() =>
    this.one() && !MERCHANT_ID.test(this.merchant().trim()) ? 'Code commerçant : lettres, chiffres, - ou _ (64 max).' : null);

  protected readonly validities = computed(() => {
    const at = (h: number) => {
      const d = new Date(Date.now() + h * 3600000);
      const t = `${d.getHours().toString().padStart(2, '0')}:${d.getMinutes().toString().padStart(2, '0')}`;
      return d.getDate() !== new Date().getDate() ? `Expire demain à ${t}` : `Expire à ${t}`;
    };
    return [
      { key: 'ONCE' as Validity, title: 'Usage unique', desc: 'Se désactive après le premier paiement', icon: 'M12 3v18M5 12h14', short: 'usage unique' },
      { key: 'H1' as Validity, title: '1 heure', desc: 'Expire 1 h après la création', icon: CLOCK, short: '1 h' },
      { key: 'H6' as Validity, title: '6 heures', desc: at(6), icon: CLOCK, short: '6 h' },
      { key: 'H24' as Validity, title: '24 heures', desc: at(24), icon: CLOCK, short: '24 h' }
    ];
  });
  protected readonly current = computed(() => this.validities().find((v) => v.key === this.validity()) ?? this.validities()[0]);
  protected readonly amountMinor = computed(() => parseAmountToMinor(this.amount()));
  protected readonly available = computed(() => { const a = this.store.courant(); return a ? a.balanceMinor - a.reservedMinor : null; });
  protected readonly availableText = computed(() => formatAmountMad(this.available() ?? 0));
  protected readonly amountText = computed(() => formatAmountMad(this.amountMinor() ?? 0));
  protected readonly amountErr = computed(() => {
    const m = this.amountMinor();
    if (m === null || m <= 0) { return 'Saisissez un montant valide.'; }
    const av = this.available();
    if (av !== null && m > av) { return `Supérieur au disponible (${formatAmount(av)} MAD).`; }
    return null;
  });
  protected readonly canNext = computed(() => {
    switch (this.step()) {
      case 2: return !this.amountErr();
      case 3: return !this.merchantErr();
      default: return true;
    }
  });

  ngOnInit(): void {
    this.store.ensure();
  }

  protected onAmt(e: Event): void {
    const el = e.target as HTMLInputElement;
    const clean = el.value.replace(/[^\d,\s]/g, '');
    el.value = clean;
    this.amount.set(clean);
  }

  protected next(): void {
    if (this.canNext()) {
      this.dir.set(1);
      this.step.update((s) => Math.min(4, s + 1));
    }
  }

  protected prev(): void {
    this.dir.set(-1);
    this.error.set(null);
    this.step.update((s) => Math.max(1, s - 1));
  }

  protected create(): void {
    const holder = this.store.holder();
    const parent = this.parent();
    const max = this.amountMinor();
    if (!holder || !max) {
      return;
    }
    if (!parent) {
      this.error.set('Il faut une carte physique active pour créer une carte virtuelle.');
      return;
    }
    this.creating.set(true);
    this.error.set(null);
    const request: VirtualCardRequest = { parentCardId: parent.id, validity: this.validity(), maxAmountMinor: max,
      merchantId: this.one() ? this.merchant().trim() : undefined };
    const fingerprint = JSON.stringify(request);
    if (fingerprint !== this.keyFor) {
      this.idempotencyKey = uuid();
      this.keyFor = fingerprint;
    }
    this.api.createVirtual(holder.id, request, this.idempotencyKey).subscribe({
      next: (reveal) => {
        this.creating.set(false);
        this.keyFor = '';
        this.store.addCard(reveal.card);
        this.handoff.put(reveal);
        void this.router.navigate(['/cartes/virtuelle/revelation'], { replaceUrl: true });
      },
      error: (e) => { this.creating.set(false); this.error.set(errorMessage(e)); }
    });
  }
}
