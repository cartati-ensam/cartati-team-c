import { Component, OnDestroy, OnInit, computed, inject, signal } from '@angular/core';
import { RouterLink } from '@angular/router';
import { formatAmountMad } from '../../../core/format';
import { VirtualCardReveal } from '../../../core/models/bank.model';
import { cardTag } from '../../../shared/ui/card-visual/card-visual.component';
import { RevealHandoff } from '../virtual-new/virtual-new.component';

const VISIBLE_S = 60;

/**
 * C-09 · Votre carte virtuelle (révélation unique). The ONLY screen where a full card number and CVV appear.
 * Visible 60 s (amber under 10 s), then blurred and wiped from memory; never shown again (no replay).
 */
@Component({
  selector: 'app-virtual-reveal',
  standalone: true,
  imports: [RouterLink],
  templateUrl: './virtual-reveal.component.html',
  styleUrl: './virtual-reveal.component.scss'
})
export class VirtualRevealComponent implements OnInit, OnDestroy {
  private readonly handoff = inject(RevealHandoff);
  /** The secret part (full PAN, CVV); set to null when hidden so it leaves memory. */
  protected readonly secret = signal<VirtualCardReveal | null>(null);
  protected readonly info = signal<{ tag: string; last4: string; max: string; once: boolean; merchant?: string; until: string } | null>(null);
  protected readonly secs = signal(VISIBLE_S);
  protected readonly copied = signal('');
  protected readonly visible = computed(() => this.secret() !== null && this.secs() > 0);
  protected readonly pct = computed(() => Math.round((this.secs() / VISIBLE_S) * 100));
  protected readonly panGroups = computed(() => (this.secret()?.pan ?? '').replace(/(\d{4})(?=\d)/g, '$1 '));
  protected readonly fields = computed(() => {
    const s = this.secret();
    return s ? [{ label: 'Numéro', value: this.panGroups() }, { label: 'Expiration', value: s.expiry }, { label: 'CVV', value: s.cvv }] : [];
  });
  private timer: ReturnType<typeof setInterval> | null = null;

  ngOnInit(): void {
    const r = this.handoff.take();
    if (!r) {
      return;
    }
    const c = r.card;
    const until = c.validUntil ? new Date(c.validUntil) : null;
    this.info.set({
      tag: c.singleUse ? 'Virtuelle · usage unique' : cardTag(c).replace('Virtuelle · ', 'Virtuelle · valable '),
      last4: r.pan.slice(-4),
      max: formatAmountMad(c.maxAmountMinor ?? 0),
      once: !!c.singleUse,
      merchant: c.merchantName,
      until: until ? `La carte reste utilisable jusqu'à ${until.getHours().toString().padStart(2, '0')}:${until.getMinutes().toString().padStart(2, '0')}.` : ''
    });
    this.secret.set(r);
    this.timer = setInterval(() => {
      const n = this.secs() - 1;
      this.secs.set(Math.max(0, n));
      if (n <= 0) {
        this.hide();
      }
    }, 1000);
  }

  ngOnDestroy(): void {
    this.hide();
  }

  protected hide(): void {
    if (this.timer) {
      clearInterval(this.timer);
      this.timer = null;
    }
    this.secs.set(0);
    // Keep the blur transition on the masked placeholders, then drop the secret.
    this.secret.set(null);
  }

  protected copy(label: string, value: string): void {
    void navigator.clipboard?.writeText(value.replace(/\s/g, '')).catch(() => undefined);
    this.copied.set(label);
  }
}
