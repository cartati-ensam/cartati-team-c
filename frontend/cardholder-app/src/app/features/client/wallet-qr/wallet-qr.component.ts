import { Component, OnDestroy, OnInit, computed, inject, input, signal } from '@angular/core';
import { RouterLink } from '@angular/router';
import { PRODUCT_META, WalletQr, lastFour } from '../../../core/models/bank.model';
import { ClientApi } from '../../../data/client/client.api';
import { errorMessage } from '../../../data/missing-endpoint';
import { qrPath } from '../../../shared/ui/qr';
import { ClientStore } from '../client-store';

const PERIMETER = 1100;

/**
 * C-11b · Payer par QR (plein écran). One-time token + cryptogram, regenerated after 60 s.
 * Read by the merchant terminal (A-06, CFL-134). Built on the phone (CFL-133): CTI2.<token>.<nonce>.<cryptogram>,
 * cryptogram = HMAC-SHA256(deviceId, token:nonce), checked once by fraud-service (P4 Safia).
 */
@Component({
  selector: 'app-wallet-qr',
  standalone: true,
  imports: [RouterLink],
  templateUrl: './wallet-qr.component.html',
  styleUrl: './wallet-qr.component.scss'
})
export class WalletQrComponent implements OnInit, OnDestroy {
  readonly id = input.required<string>();
  private readonly api = inject(ClientApi);
  private readonly store = inject(ClientStore);
  protected readonly perimeter = PERIMETER;
  protected readonly qr = signal<WalletQr | null>(null);
  protected readonly error = signal<string | null>(null);
  protected readonly left = signal(60);
  private timer: ReturnType<typeof setInterval> | null = null;

  protected readonly card = computed(() => this.store.card(this.id()));
  protected readonly product = computed(() => { const c = this.card(); return c ? PRODUCT_META[c.productType].label : ''; });
  protected readonly svg = computed(() => { const q = this.qr(); return q ? qrPath(q.payload) : null; });
  protected readonly offset = computed(() => PERIMETER * (1 - Math.max(0, this.left()) / 60));
  protected readonly mmss = computed(() => `${Math.floor(this.left() / 60)}:${(this.left() % 60).toString().padStart(2, '0')}`);

  ngOnInit(): void {
    this.store.ensure();
    this.generate();
  }

  ngOnDestroy(): void {
    this.stop();
    this.qr.set(null);
  }

  protected last4(masked: string): string {
    return lastFour(masked);
  }

  protected generate(): void {
    this.stop();
    this.error.set(null);
    this.qr.set(null);
    this.api.walletQr(this.id()).subscribe({
      next: (q) => {
        this.qr.set(q);
        const tick = () => {
          const s = Math.max(0, Math.round((new Date(q.expiresAt).getTime() - Date.now()) / 1000));
          this.left.set(Math.min(60, s));
          if (s <= 0) {
            this.generate(); // expired: a new one-time code
          }
        };
        tick();
        this.timer = setInterval(tick, 1000);
      },
      error: (e) => this.error.set(errorMessage(e))
    });
  }

  private stop(): void {
    if (this.timer) {
      clearInterval(this.timer);
      this.timer = null;
    }
  }
}
