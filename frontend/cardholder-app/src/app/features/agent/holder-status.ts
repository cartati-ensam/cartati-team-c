import { USER_STATUS_META, displayStatus } from '../../core/models/auth.model';
import { Cardholder } from '../../core/models/bank.model';

/** Actif / Bloqué / Verrouillé (BLOCKED + lockedAt = 5 failed logins). */
export function holderStatus(h: Pick<Cardholder, 'status' | 'lockedAt'>): { label: string; badge: string } {
  return USER_STATUS_META[displayStatus(h)];
}
