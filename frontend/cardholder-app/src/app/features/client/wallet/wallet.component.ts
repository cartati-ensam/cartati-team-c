import { Component, OnInit, inject, signal } from '@angular/core';
import { RouterLink } from '@angular/router';
import { Card, effectiveStatus } from '../../../core/models/bank.model';
import { ClientApi } from '../../../data/client/client.api';
import { errorMessage } from '../../../data/missing-endpoint';
import { CardVisualComponent } from '../../../shared/ui/card-visual/card-visual.component';
import { ToastService } from '../../../shared/ui/toast.service';
import { ClientStore } from '../client-store';

/** C-11 · Portefeuille mobile — /portefeuille (bonus). Token only, never the card number. card-service POST/DELETE /api/cards/{id}/wallet (CFL-133). */
@Component({
  selector: 'app-wallet',
  standalone: true,
  imports: [RouterLink, CardVisualComponent],
  templateUrl: './wallet.component.html',
  styleUrl: './wallet.component.scss'
})
export class WalletComponent implements OnInit {
  protected readonly store = inject(ClientStore);
  private readonly api = inject(ClientApi);
  private readonly toast = inject(ToastService);
  protected readonly busy = signal<string | null>(null);

  ngOnInit(): void {
    this.store.ensure();
  }

  protected usable(c: Card): boolean {
    return effectiveStatus(c) === 'ACTIVE';
  }

  protected remove(c: Card): void {
    this.busy.set(c.id);
    this.api.removeFromWallet(c.id).subscribe({
      next: (updated) => { this.busy.set(null); this.store.patchCard(updated); this.toast.show('Carte retirée du portefeuille'); },
      error: (e) => { this.busy.set(null); this.toast.show(errorMessage(e), 'err'); }
    });
  }
}
