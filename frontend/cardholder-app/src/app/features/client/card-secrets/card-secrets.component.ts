import { Component, OnDestroy, OnInit, computed, inject, input, signal } from '@angular/core';
import { RouterLink } from '@angular/router';
import { Card, CardDetails, PRODUCT_META } from '../../../core/models/bank.model';
import { ClientApi } from '../../../data/client/client.api';
import { errorMessage } from '../../../data/missing-endpoint';
import { cardTag } from '../../../shared/ui/card-visual/card-visual.component';
import { ClientStore } from '../client-store';

const VISIBLE_S = 30;
const SEQUENCES = ['012345', '123456', '234567', '345678', '456789', '987654', '876543', '765432', '654321', '543210'];

type Step = 'loading' | 'create' | 'enter' | 'shown' | 'hidden' | 'locked' | 'error';

/**
 * C-13 · Données de la carte — /cartes/:id/donnees (CFL-167).
 * The holder types his e-code, then sees the full number, expiry and CVV of HIS card for 30 s, with copy buttons
 * (to paste them in the merchant terminal). First time: he chooses the e-code. 5 wrong tries lock it: only the agency
 * resets it. The details are dropped from memory when hidden; nothing is stored by the app.
 * card-service (P6 Soufiane): GET/PUT /api/cardholders/me/ecode, POST /api/cards/{id}/details.
 */
@Component({
  selector: 'app-card-secrets',
  standalone: true,
  imports: [RouterLink],
  templateUrl: './card-secrets.component.html',
  styleUrl: '../virtual-reveal/virtual-reveal.component.scss'
})
export class CardSecretsComponent implements OnInit, OnDestroy {
  readonly id = input.required<string>();
  private readonly api = inject(ClientApi);
  private readonly store = inject(ClientStore);

  protected readonly step = signal<Step>('loading');
  protected readonly busy = signal(false);
  protected readonly error = signal<string | null>(null);
  protected readonly code = signal('');
  protected readonly confirm = signal('');
  /** The secret part; set to null when hidden so it leaves memory. */
  protected readonly secret = signal<CardDetails | null>(null);
  protected readonly secs = signal(VISIBLE_S);
  protected readonly copied = signal('');
  private readonly fetched = signal<Card | null>(null);
  private timer: ReturnType<typeof setInterval> | null = null;

  protected readonly card = computed(() => this.store.card(this.id()) ?? this.fetched());
  protected readonly cls = computed(() => { const c = this.card(); return c ? PRODUCT_META[c.productType].cls : ''; });
  protected readonly tag = computed(() => { const c = this.card(); return c ? cardTag(c) : ''; });
  protected readonly last4 = computed(() => this.card()?.maskedPan.slice(-4) ?? '••••');
  protected readonly pct = computed(() => Math.round((this.secs() / VISIBLE_S) * 100));
  protected readonly panGroups = computed(() => (this.secret()?.pan ?? '').replace(/(\d{4})(?=\d)/g, '$1 '));
  protected readonly fields = computed(() => {
    const s = this.secret();
    if (!s) { return []; }
    return [
      { label: 'Numéro', value: this.panGroups(), copy: s.pan },
      { label: 'Expiration', value: s.expiry, copy: s.expiry },
      ...(s.cvv ? [{ label: 'CVV', value: s.cvv, copy: s.cvv }] : [])
    ];
  });
  /** Client-side check of the new e-code, the same rules as card-service (it checks again). */
  protected readonly createErr = computed(() => {
    const c = this.code();
    if (!c) { return null; }
    if (!/^[0-9]{6}$/.test(c)) { return 'L\'e-code doit contenir 6 chiffres.'; }
    if (new Set(c).size === 1 || SEQUENCES.includes(c)) { return 'Trop simple : évitez les chiffres identiques ou qui se suivent.'; }
    if (this.confirm() && this.confirm() !== c) { return 'Les deux e-codes ne sont pas identiques.'; }
    return null;
  });

  ngOnInit(): void {
    this.store.ensure();
    this.api.card(this.id()).subscribe({ next: (c) => this.fetched.set(c), error: () => undefined });
    this.api.ecodeStatus().subscribe({
      next: (s) => this.step.set(s.locked ? 'locked' : s.set ? 'enter' : 'create'),
      error: (e) => { this.error.set(errorMessage(e)); this.step.set('error'); }
    });
  }

  ngOnDestroy(): void {
    this.hide();
  }

  protected digits(value: string): string {
    return value.replace(/\D/g, '').slice(0, 6);
  }

  protected create(): void {
    if (this.busy() || this.createErr() || this.code().length !== 6 || this.confirm() !== this.code()) { return; }
    this.busy.set(true);
    this.error.set(null);
    this.api.createEcode(this.code()).subscribe({
      next: () => { this.busy.set(false); this.reset(); this.step.set('enter'); },
      error: (e) => {
        this.busy.set(false);
        if (e?.error?.code === 'ECODE_ALREADY_SET') { this.reset(); this.step.set('enter'); }
        this.error.set(errorMessage(e));
      }
    });
  }

  protected reveal(): void {
    if (this.busy() || this.code().length !== 6) { return; }
    this.busy.set(true);
    this.error.set(null);
    this.api.cardDetails(this.id(), this.code()).subscribe({
      next: (d) => { this.busy.set(false); this.reset(); this.show(d); },
      error: (e) => {
        this.busy.set(false);
        this.code.set('');
        const code = e?.error?.code;
        if (code === 'ECODE_LOCKED') { this.step.set('locked'); return; }
        if (code === 'ECODE_NOT_SET') { this.step.set('create'); }
        this.error.set(errorMessage(e));
      }
    });
  }

  protected hide(): void {
    if (this.timer) {
      clearInterval(this.timer);
      this.timer = null;
    }
    this.secs.set(0);
    this.secret.set(null);
    if (this.step() === 'shown') { this.step.set('hidden'); }
  }

  protected again(): void {
    this.error.set(null);
    this.step.set('enter');
  }

  protected copy(label: string, value: string): void {
    void navigator.clipboard?.writeText(value.replace(/\s/g, '')).catch(() => undefined);
    this.copied.set(label);
  }

  private show(d: CardDetails): void {
    this.secret.set(d);
    this.copied.set('');
    this.secs.set(VISIBLE_S);
    this.step.set('shown');
    this.timer = setInterval(() => {
      const n = this.secs() - 1;
      this.secs.set(Math.max(0, n));
      if (n <= 0) { this.hide(); }
    }, 1000);
  }

  private reset(): void {
    this.code.set('');
    this.confirm.set('');
  }
}
