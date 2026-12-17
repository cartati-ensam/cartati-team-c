import { Component, OnDestroy, OnInit, computed, inject, signal } from '@angular/core';
import { RouterLink } from '@angular/router';
import { formatAmountMad } from '../../../core/format';
import { OtpChallenge, panFace } from '../../../core/models/bank.model';
import { ClientApi } from '../../../data/client/client.api';
import { errorMessage } from '../../../data/missing-endpoint';
import { CardDetailLinkPipe } from '../card-link.pipe';
import { ClientStore } from '../client-store';

const VALIDITY_S = 180;
const CIRC = 578;

/**
 * C-07 · Confirmer un paiement (OTP) — /securite/otp. Simplified 3-D Secure: the code the merchant terminal (A-08) asks for.
 * issuer-service (P5 Btissam): MISSING-ENDPOINT ISS-06. The code is shown, never logged.
 */
@Component({
  selector: 'app-otp',
  standalone: true,
  imports: [RouterLink, CardDetailLinkPipe],
  templateUrl: './otp.component.html',
  styleUrl: './otp.component.scss'
})
export class OtpComponent implements OnInit, OnDestroy {
  private readonly api = inject(ClientApi);
  protected readonly store = inject(ClientStore);
  protected readonly challenge = signal<OtpChallenge | null>(null);
  protected readonly loaded = signal(false);
  protected readonly error = signal<string | null>(null);
  protected readonly left = signal(VALIDITY_S);
  protected readonly circ = CIRC;
  private timer: ReturnType<typeof setInterval> | null = null;

  protected readonly offset = computed(() => CIRC * (1 - Math.max(0, this.left()) / VALIDITY_S));
  protected readonly mmss = computed(() => {
    const s = Math.max(0, this.left());
    return `${Math.floor(s / 60).toString().padStart(2, '0')}:${(s % 60).toString().padStart(2, '0')}`;
  });
  protected readonly amount = computed(() => formatAmountMad(this.challenge()?.amountMinor ?? 0));
  protected readonly pan = computed(() => panFace(this.challenge()?.maskedPan ?? ''));

  ngOnInit(): void {
    this.store.ensure();
    this.load();
  }

  ngOnDestroy(): void {
    this.stop();
    this.challenge.set(null);
  }

  protected load(): void {
    this.stop();
    this.error.set(null);
    this.loaded.set(false);
    this.api.pendingOtp().subscribe({
      next: (c) => {
        this.challenge.set(c);
        this.loaded.set(true);
        if (c) {
          this.tick(c);
          this.timer = setInterval(() => this.tick(c), 1000);
        }
      },
      error: (e) => { this.loaded.set(true); this.error.set(errorMessage(e)); }
    });
  }

  private tick(c: OtpChallenge): void {
    const s = Math.round((new Date(c.expiresAt).getTime() - Date.now()) / 1000);
    this.left.set(Math.min(VALIDITY_S, s));
    if (s <= 0) {
      this.stop();
    }
  }

  private stop(): void {
    if (this.timer) {
      clearInterval(this.timer);
      this.timer = null;
    }
  }
}
