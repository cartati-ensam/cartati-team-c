import { Component, OnDestroy, OnInit, inject, signal } from '@angular/core';
import { Subscription } from 'rxjs';
import { MadPipe, txReference, yesterdayUtc } from '../../../core/format';
import { AdminApi, Discrepancy, DiscrepancyKind, ReconciliationReport, RefusalReason } from '../../../data/admin/admin.api';
import { errorMessage } from '../../../data/missing-endpoint';
import { BoTopbarComponent } from '../../../shared/ui/bo-topbar/bo-topbar.component';

const KINDS: Record<DiscrepancyKind, { label: string; badge: string }> = {
  MISSING_AT_CLEARING: { label: 'Absente de la compensation', badge: 'b-att' },
  MISSING_AT_ISSUER: { label: 'Absente chez l’émetteur', badge: 'b-ref' },
  AMOUNT_MISMATCH: { label: 'Montants différents', badge: 'b-rem' }
};

const REASONS: Record<RefusalReason, string> = {
  UNKNOWN_PAYMENT: 'paiement inconnu',
  NOT_APPROVED: 'paiement non autorisé',
  REVERSED: 'paiement annulé',
  RELEASED: 'réservation expirée',
  ABOVE_AUTHORIZED_AMOUNT: 'montant supérieur au montant autorisé',
  OTHER_CURRENCY: 'devise différente',
  OTHER_AMOUNT: 'déjà débité avec un autre montant'
};

const STATUSES: Record<ReconciliationReport['status'], string> = { RUNNING: 'En cours', COMPLETED: 'Terminée', FAILED: 'En échec' };

/** D-04 · Réconciliation — /admin/reconciliation (CFL-118). The discrepancies of one day, chosen by date. */
@Component({
  selector: 'app-reconciliation',
  standalone: true,
  imports: [BoTopbarComponent, MadPipe],
  templateUrl: './reconciliation.component.html',
  styleUrl: './reconciliation.component.scss'
})
export class ReconciliationComponent implements OnInit, OnDestroy {
  private readonly api = inject(AdminApi);
  /** The last day that can have a report: the clearing file of a day is ready the next day. */
  protected readonly lastDay = yesterdayUtc();
  protected readonly date = signal(this.lastDay);
  protected readonly report = signal<ReconciliationReport | null>(null);
  protected readonly loading = signal(false);
  protected readonly notFound = signal(false);
  protected readonly error = signal<string | null>(null);
  private request?: Subscription;

  ngOnInit(): void { this.load(); }
  ngOnDestroy(): void { this.request?.unsubscribe(); }

  /** An emptied field keeps the current day. */
  protected setDate(date: string): void {
    if (date) {
      this.date.set(date);
      this.load();
    }
  }

  private load(): void {
    this.request?.unsubscribe();   // a slow answer for the previous day must not replace this one
    this.report.set(null);
    this.notFound.set(false);
    this.error.set(null);
    this.loading.set(true);
    this.request = this.api.reconciliationReport(this.date()).subscribe({
      next: (r) => { this.report.set(r); this.loading.set(false); },
      error: (e) => {
        this.loading.set(false);
        if (e?.status === 404) {
          this.notFound.set(true);
        } else {
          this.error.set(errorMessage(e));
        }
      }
    });
  }

  protected kind(d: Discrepancy) { return KINDS[d.kind]; }
  protected reason(d: Discrepancy): string | null { return d.refusalReason ? REASONS[d.refusalReason] : null; }
  protected statusLabel(r: ReconciliationReport): string { return STATUSES[r.status]; }
  protected payment(d: Discrepancy): string { return txReference(d.transactionId); }
  protected reference(d: Discrepancy): string { return d.type === 'REFUND' ? txReference(d.operationId, 'RB') : this.payment(d); }
}
