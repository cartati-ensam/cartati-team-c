import { ChangeDetectionStrategy, Component, computed, input } from '@angular/core';
import { formatAmountMad, formatDate } from '../../../core/format';
import { CARD_STATUS_META, Card, PRODUCT_META, effectiveStatus, lastFour, panFace } from '../../../core/models/bank.model';

/** "4 h 12" left on a virtual card, or "usage unique". */
export function virtualLeft(card: Card, now = Date.now()): string {
  if (card.singleUse) {
    return 'usage unique';
  }
  if (!card.validUntil) {
    return '';
  }
  const ms = new Date(card.validUntil).getTime() - now;
  if (ms <= 0) {
    return 'expirée';
  }
  const h = Math.floor(ms / 3600000);
  const m = Math.floor((ms % 3600000) / 60000);
  return h > 0 ? `${h} h ${m.toString().padStart(2, '0')}` : `${m} min`;
}

export function cardTag(card: Card, wallet = false): string {
  if (wallet) {
    return 'Portefeuille';
  }
  if (card.productType === 'VIRTUAL') {
    const left = virtualLeft(card);
    return left ? `Virtuelle · ${left}` : 'Virtuelle';
  }
  return PRODUCT_META[card.productType].label;
}

/** An unknown amount is a dash: 0,00 would say the card is empty. */
function amountOrDash(amountMinor?: number): string {
  return amountMinor === undefined ? '—' : formatAmountMad(amountMinor);
}

/** Bottom-left label/value of the card face (Expire, Solde, Plafond, Utilisée, Carte). */
export function cardMeta(card: Card, wallet = false): { label: string; value: string } {
  const pad = (n: number) => n.toString().padStart(2, '0');
  if (wallet) {
    return { label: 'Carte', value: `•••• ${lastFour(card.maskedPan)}` };
  }
  if (card.productType === 'PREPAID') {
    return { label: 'Solde', value: amountOrDash(card.balanceMinor) };
  }
  if (card.productType === 'VIRTUAL') {
    if (card.singleUse && card.used) {
      return { label: 'Utilisée', value: card.validUntil ? formatDate(card.validUntil, 'short') : '—' };
    }
    return { label: 'Plafond', value: amountOrDash(card.maxAmountMinor) };
  }
  return { label: 'Expire', value: `${pad(card.expiryMonth)}/${pad(card.expiryYear % 100)}` };
}

/**
 * The card face of the design (cartati.css .cv): colour = product, visual treatment = status,
 * badge always top right. Blocked = frosted veil (fades 420 ms), opposed = red band, expired = grey.
 * wallet = the wallet token face: shows the token, never the card number.
 */
@Component({
  selector: 'app-card-visual',
  standalone: true,
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './card-visual.component.html',
  styleUrl: './card-visual.component.scss'
})
export class CardVisualComponent {
  readonly card = input.required<Card>();
  readonly mini = input(false);
  readonly wallet = input(false);
  readonly badge = input(true);
  /** Show the holder name instead of the product meta (C-03 big card). */
  readonly holder = input(false);

  protected readonly status = computed(() => effectiveStatus(this.card()));
  protected readonly meta = computed(() => CARD_STATUS_META[this.status()]);
  protected readonly cls = computed(() => `${this.wallet() ? 'cv-wallet' : PRODUCT_META[this.card().productType].cls} ${this.meta().cls}`);
  protected readonly tag = computed(() => cardTag(this.card(), this.wallet()));
  protected readonly pan = computed(() => this.wallet() ? `Jeton •••• ${(this.card().walletToken ?? '').replace('tok_', '')}` : panFace(this.card().maskedPan));
  protected readonly metaLV = computed(() => cardMeta(this.card(), this.wallet()));
  protected readonly aria = computed(() => `Carte ${this.tag()} se terminant par ${lastFour(this.card().maskedPan)}, ${this.meta().label}`);
}
