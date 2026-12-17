import { Component, OnInit, computed, inject, input, signal } from '@angular/core';
import { RouterLink } from '@angular/router';
import { formatAmount, formatDate, relativeDate } from '../../../core/format';
import { Operation, STATUS_META, panFace, refusalMessage } from '../../../core/models/bank.model';
import { ClientApi } from '../../../data/client/client.api';
import { errorMessage } from '../../../data/missing-endpoint';
import { opAmount, opIcon } from '../../../shared/ui/op-row/op-row.component';

const TYPE_LABEL: Record<string, string> = {
  ECOMMERCE: 'Paiement en ligne · 3-D Secure', TERMINAL: 'Paiement par carte · terminal', WALLET_QR: 'Paiement par QR · portefeuille'
};

/** C-06 · Détail opération — /operations/:id. MISSING-ENDPOINT CRD-02 (GET /api/operations/{id}). */
@Component({
  selector: 'app-operation-detail',
  standalone: true,
  imports: [RouterLink],
  templateUrl: './operation-detail.component.html',
  styleUrl: './operation-detail.component.scss'
})
export class OperationDetailComponent implements OnInit {
  readonly id = input.required<string>();
  private readonly api = inject(ClientApi);
  protected readonly op = signal<Operation | null>(null);
  protected readonly error = signal<string | null>(null);

  protected readonly icon = computed(() => opIcon(this.op()?.type ?? 'PAIEMENT'));
  protected readonly amount = computed(() => { const o = this.op(); return o ? opAmount(o) : { text: '', color: '', struck: false }; });
  protected readonly meta = computed(() => STATUS_META[this.op()?.status ?? 'EN_ATTENTE']);
  protected readonly refusal = computed(() => refusalMessage(this.op()?.refusalCode));
  protected readonly pan = computed(() => panFace(this.op()?.maskedPan ?? ''));
  protected readonly full = computed(() => formatDate(this.op()?.at ?? ''));
  protected readonly rel = computed(() => relativeDate(this.op()?.at ?? ''));
  protected readonly after = computed(() => formatAmount(this.op()?.balanceAfterMinor ?? 0));
  protected readonly typeLabel = computed(() => {
    const o = this.op();
    if (!o) { return ''; }
    switch (o.type) {
      case 'REMBOURSEMENT': return 'Remboursement commerçant';
      case 'ANNULATION': return 'Annulation avant encaissement';
      case 'RECHARGE': return 'Recharge de carte prépayée';
      case 'DEPOT': return 'Dépôt en agence';
      default: return TYPE_LABEL[o.channel ?? 'TERMINAL'];
    }
  });

  ngOnInit(): void {
    this.api.operation(this.id()).subscribe({ next: (o) => this.op.set(o), error: (e) => this.error.set(errorMessage(e)) });
  }

  protected money(minor: number): string {
    return formatAmount(minor);
  }

  protected short(iso: string): string {
    return formatDate(iso, 'short');
  }
}
