import { Component, OnInit, computed, inject, signal } from '@angular/core';
import { IonContent, IonInfiniteScroll, IonInfiniteScrollContent } from '@ionic/angular/standalone';
import { dayLabel } from '../../../core/format';
import { Operation, OperationFilter, lastFour } from '../../../core/models/bank.model';
import { ClientApi } from '../../../data/client/client.api';
import { errorMessage } from '../../../data/missing-endpoint';
import { OpRowComponent } from '../../../shared/ui/op-row/op-row.component';
import { ClientStore } from '../client-store';

const PAGE = 8;
const TYPES: { key: OperationFilter; label: string }[] = [
  { key: 'ALL', label: 'Tout' }, { key: 'PAIEMENT', label: 'Paiements' }, { key: 'REMBOURSEMENT', label: 'Remboursements' },
  { key: 'RECHARGE', label: 'Recharges' }, { key: 'ANNULATION', label: 'Annulations' }
];

/**
 * C-05 · Opérations — /operations. Grouped by day, filter chips (type, card, month), infinite scroll with skeleton rows.
 * card-service: history fed by card.operation.recorded — MISSING-ENDPOINT CRD-02.
 */
@Component({
  selector: 'app-operations',
  standalone: true,
  imports: [IonContent, IonInfiniteScroll, IonInfiniteScrollContent, OpRowComponent],
  templateUrl: './operations.component.html',
  styleUrl: './operations.component.scss'
})
export class OperationsComponent implements OnInit {
  protected readonly store = inject(ClientStore);
  private readonly api = inject(ClientApi);
  protected readonly types = TYPES;

  protected readonly type = signal<OperationFilter>('ALL');
  protected readonly cardId = signal('');
  protected readonly month = signal('');
  protected readonly ops = signal<Operation[]>([]);
  protected readonly loading = signal(false);
  protected readonly error = signal<string | null>(null);
  private page = 0;
  private total = 0;
  private gen = 0;

  protected readonly hasMore = computed(() => this.ops().length < this.totalSig());
  private readonly totalSig = signal(0);

  protected readonly months = computed(() => {
    const seen = new Map<string, string>();
    for (const o of this.ops()) {
      const d = new Date(o.at);
      const key = `${d.getFullYear()}-${d.getMonth()}`;
      if (!seen.has(key)) {
        const l = d.toLocaleDateString('fr-FR', { month: 'long', year: 'numeric' });
        seen.set(key, l.charAt(0).toUpperCase() + l.slice(1));
      }
    }
    return [...seen].map(([key, label]) => ({ key, label }));
  });

  protected readonly days = computed(() => {
    const groups: { label: string; ops: Operation[] }[] = [];
    const m = this.month();
    for (const o of this.ops()) {
      const d = new Date(o.at);
      if (m && `${d.getFullYear()}-${d.getMonth()}` !== m) {
        continue;
      }
      const label = dayLabel(o.at);
      const last = groups[groups.length - 1];
      if (last && last.label === label) {
        last.ops.push(o);
      } else {
        groups.push({ label, ops: [o] });
      }
    }
    return groups;
  });

  ngOnInit(): void {
    this.store.load().subscribe({ next: () => this.reload(), error: (e) => this.error.set(errorMessage(e)) });
  }

  protected last4(masked: string): string {
    return lastFour(masked);
  }

  protected setType(t: OperationFilter): void {
    this.type.set(t);
    this.reload();
  }

  protected setCard(id: string): void {
    this.cardId.set(id);
    this.reload();
  }

  protected more(e: Event): void {
    this.fetch(() => void (e.target as HTMLIonInfiniteScrollElement).complete());
  }

  private reload(): void {
    this.gen++;
    this.page = 0;
    this.total = 0;
    this.ops.set([]);
    this.totalSig.set(0);
    this.fetch();
  }

  private fetch(done?: () => void): void {
    const h = this.store.holder();
    if (!h) {
      done?.();
      return;
    }
    const gen = this.gen;
    this.loading.set(true);
    this.error.set(null);
    this.api.operations(h.id, { type: this.type(), cardId: this.cardId() || undefined, page: this.page, size: PAGE }).subscribe({
      next: (p) => {
        if (gen !== this.gen) { done?.(); return; }
        this.page++;
        this.total = p.totalElements;
        this.totalSig.set(this.total);
        this.ops.update((list) => [...list, ...p.content]);
        this.loading.set(false);
        done?.();
      },
      error: (e) => { this.loading.set(false); this.error.set(errorMessage(e)); done?.(); }
    });
  }
}
