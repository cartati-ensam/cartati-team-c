import { Component, OnInit, computed, inject, input, signal } from '@angular/core';
import { RouterLink } from '@angular/router';
import { CardLimits, PRODUCT_META, panFace } from '../../../core/models/bank.model';
import { ClientApi, DEFAULT_BOUNDS } from '../../../data/client/client.api';
import { errorMessage } from '../../../data/missing-endpoint';
import { ToastService } from '../../../shared/ui/toast.service';
import { ClientStore } from '../client-store';

interface LimitView {
  key: 'daily' | 'monthly';
  title: string;
  reset: string;
  when: string;
  usedMad: number | null;
  minMad: number;
  maxMad: number;
  step: number;
}

const mad = (n: number) => String(n).replace(/\B(?=(\d{3})+(?!\d))/g, ' ');

/**
 * C-04 · Plafonds — /cartes/:id/plafonds.
 * card-service: GET/PUT /api/cards/{id}/limits (exist; the bounds come with GET since CFL-155).
 * Usage: issuer-service GET /api/issuer/cards/{id}/usage (CFL-156); the bars are hidden while the issuer does not know the card.
 */
@Component({
  selector: 'app-limits',
  standalone: true,
  imports: [RouterLink],
  templateUrl: './limits.component.html',
  styleUrl: './limits.component.scss'
})
export class LimitsComponent implements OnInit {
  readonly id = input.required<string>();
  private readonly api = inject(ClientApi);
  private readonly store = inject(ClientStore);
  private readonly toast = inject(ToastService);

  protected readonly limits = signal<CardLimits | null>(null);
  protected readonly daily = signal(0);
  protected readonly monthly = signal(0);
  protected readonly saving = signal(false);
  protected readonly error = signal<string | null>(null);

  protected readonly subtitle = computed(() => {
    const c = this.store.card(this.id());
    return c ? `${PRODUCT_META[c.productType].label} · ${panFace(c.maskedPan)}` : '';
  });
  protected readonly views = computed<LimitView[]>(() => {
    const l = this.limits();
    const b = l?.bounds ?? DEFAULT_BOUNDS;
    return [
      { key: 'daily', title: 'Plafond journalier', reset: 'remise à zéro à minuit', when: 'aujourd’hui', usedMad: l?.usage ? Math.round(l.usage.todayMinor / 100) : null,
        minMad: b.dailyMin / 100, maxMad: b.dailyMax / 100, step: 100 },
      { key: 'monthly', title: 'Plafond mensuel', reset: 'remise à zéro le 1er', when: 'ce mois-ci', usedMad: l?.usage ? Math.round(l.usage.monthMinor / 100) : null,
        minMad: b.monthlyMin / 100, maxMad: b.monthlyMax / 100, step: 500 }
    ];
  });
  protected readonly invalid = computed(() => this.daily() > this.monthly());
  protected readonly dirty = computed(() => {
    const l = this.limits();
    return !!l && (this.daily() * 100 !== l.dailyLimitMinor || this.monthly() * 100 !== l.monthlyLimitMinor);
  });

  ngOnInit(): void {
    this.store.ensure();
    this.api.limits(this.id()).subscribe({
      next: (l) => this.reset(l),
      error: (e) => this.error.set(errorMessage(e))
    });
  }

  protected value(key: LimitView['key']): number {
    return key === 'daily' ? this.daily() : this.monthly();
  }

  protected fmt(n: number): string {
    return mad(n);
  }

  protected pct(l: LimitView): number {
    const cap = this.value(l.key);
    return cap > 0 && l.usedMad !== null ? Math.min(100, Math.round((l.usedMad / cap) * 100)) : 0;
  }

  protected onSlide(l: LimitView, e: Event): void {
    this.set(l, Number((e.target as HTMLInputElement).value));
  }

  protected onInput(l: LimitView, e: Event): void {
    const el = e.target as HTMLInputElement;
    const v = parseInt(el.value.replace(/\D/g, ''), 10);
    if (!Number.isNaN(v)) {
      this.set(l, Math.max(l.minMad, Math.min(l.maxMad, v)));
    }
    el.value = mad(this.value(l.key));
  }

  protected save(): void {
    this.saving.set(true);
    this.api.updateLimits(this.id(), this.daily() * 100, this.monthly() * 100).subscribe({
      next: (l) => {
        this.saving.set(false);
        this.reset({ ...this.limits(), ...l });
        this.toast.show('Plafonds enregistrés');
      },
      error: (e) => { this.saving.set(false); this.toast.show(errorMessage(e), 'err'); }
    });
  }

  private set(l: LimitView, v: number): void {
    (l.key === 'daily' ? this.daily : this.monthly).set(v);
  }

  private reset(l: CardLimits): void {
    this.limits.set(l);
    this.daily.set(Math.round(l.dailyLimitMinor / 100));
    this.monthly.set(Math.round(l.monthlyLimitMinor / 100));
  }
}
