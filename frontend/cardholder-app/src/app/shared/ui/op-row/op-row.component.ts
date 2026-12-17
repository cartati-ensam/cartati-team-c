import { ChangeDetectionStrategy, Component, computed, input } from '@angular/core';
import { RouterLink } from '@angular/router';
import { formatAmount, formatDate, relativeDate } from '../../../core/format';
import { Operation, OperationType, STATUS_META, refusalMessage } from '../../../core/models/bank.model';

const ICONS: Record<OperationType, string> = {
  PAIEMENT: 'M2 5h20v14H2zM2 10h20',
  REMBOURSEMENT: 'M9 6L4 11l5 5M4 11h11a5 5 0 0 1 0 10h-3',
  ANNULATION: 'M5.6 18.4L18.4 5.6M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18z',
  RECHARGE: 'M12 5v14M5 12h14',
  DEPOT: 'M12 3v12M7 10l5 5 5-5M4 21h16'
};

export function opIcon(type: OperationType): { path: string; bg: string; fg: string } {
  const credit = type === 'REMBOURSEMENT' || type === 'RECHARGE' || type === 'DEPOT';
  return {
    path: ICONS[type],
    bg: credit ? '#DCFCE7' : type === 'ANNULATION' ? '#E7E5E4' : 'var(--a-soft)',
    fg: credit ? '#15803D' : type === 'ANNULATION' ? '#57534E' : 'var(--a600)'
  };
}

/** "− 1 234,56 MAD", "+ 189,00 MAD" or "4 999,00 MAD" (struck through: no money moved). */
export function opAmount(op: Operation): { text: string; color: string; struck: boolean } {
  const struck = op.status === 'REFUSEE' || op.status === 'ANNULEE';
  const sign = struck || op.signedMinor === 0 ? '' : op.signedMinor > 0 ? '+ ' : '− ';
  return {
    text: `${sign}${formatAmount(op.amountMinor)} MAD`,
    color: op.signedMinor > 0 && !struck ? '#15803D' : struck ? '#7C6F74' : 'var(--a900)',
    struck
  };
}

/** One operation line (C-01, C-03, C-05). EN_ATTENTE pulses amber, never green. */
@Component({
  selector: 'app-op-row',
  standalone: true,
  imports: [RouterLink],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './op-row.component.html',
  styleUrl: './op-row.component.scss'
})
export class OpRowComponent {
  readonly op = input.required<Operation>();
  /** 'time' in day groups (C-05), 'relative' in short lists (C-01, C-03). */
  readonly timeMode = input<'time' | 'relative'>('relative');

  protected readonly icon = computed(() => opIcon(this.op().type));
  protected readonly meta = computed(() => STATUS_META[this.op().status]);
  protected readonly statusLabel = computed(() => this.op().status === 'REFUSEE' ? `Refusée · ${refusalMessage(this.op().refusalCode)}` : this.meta().label);
  protected readonly amount = computed(() => opAmount(this.op()));
  protected readonly after = computed(() => formatAmount(this.op().balanceAfterMinor ?? 0));
  protected readonly when = computed(() => this.timeMode() === 'time' ? formatDate(this.op().at, 'time') : relativeDate(this.op().at));
}
