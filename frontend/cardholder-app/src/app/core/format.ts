import { Pipe, PipeTransform } from '@angular/core';

/** Integer minor units only (never floating point money). 123456 -> "1 234,56". */
export function formatAmount(amountMinor: number): string {
  const negative = amountMinor < 0;
  const abs = Math.abs(Math.trunc(amountMinor));
  const units = Math.floor(abs / 100).toString().replace(/\B(?=(\d{3})+(?!\d))/g, ' ');
  const cents = (abs % 100).toString().padStart(2, '0');
  return `${negative ? '− ' : ''}${units},${cents}`;
}

export function formatAmountMad(amountMinor: number): string {
  return `${formatAmount(amountMinor)} MAD`;
}

/** "1 234,5" -> 123450; null when the text is not a valid amount (max 2 decimals). */
export function parseAmountToMinor(text: string): number | null {
  const clean = text.replace(/\s/g, '').replace(',', '.');
  if (!/^\d+(\.\d{0,2})?$/.test(clean)) {
    return null;
  }
  const [units, decimals = ''] = clean.split('.');
  return Number(units) * 100 + Number(decimals.padEnd(2, '0'));
}

/** Signed display: "+ 189,00" / "− 42,00" / "75,00" (nothing moved). */
export function signedAmount(signedMinor: number, amountMinor: number): string {
  if (signedMinor > 0) {
    return `+ ${formatAmount(signedMinor)}`;
  }
  if (signedMinor < 0) {
    return `− ${formatAmount(-signedMinor)}`;
  }
  return formatAmount(amountMinor);
}

@Pipe({ name: 'mad', standalone: true })
export class MadPipe implements PipeTransform {
  transform(amountMinor: number | null | undefined, withCurrency = true): string {
    if (amountMinor === null || amountMinor === undefined) {
      return '—';
    }
    return withCurrency ? formatAmountMad(amountMinor) : formatAmount(amountMinor);
  }
}

const pad = (n: number) => n.toString().padStart(2, '0');

export function formatDate(iso: string, mode: 'full' | 'short' | 'time' | 'day' = 'full'): string {
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) {
    return iso;
  }
  const day = `${pad(d.getDate())}/${pad(d.getMonth() + 1)}`;
  const time = `${pad(d.getHours())}:${pad(d.getMinutes())}`;
  switch (mode) {
    case 'short': return `${day} ${time}`;
    case 'time': return time;
    case 'day': return `${day}/${d.getFullYear()}`;
    default: return `${day}/${d.getFullYear()} ${time}`;
  }
}

@Pipe({ name: 'frDate', standalone: true })
export class FrDatePipe implements PipeTransform {
  transform(iso: string | null | undefined, mode: 'full' | 'short' | 'time' | 'day' = 'full'): string {
    return iso ? formatDate(iso, mode) : '—';
  }
}

/** "il y a 5 min", "Aujourd'hui 10:36", "Hier 09:41", "14/12 18:20". */
export function relativeDate(iso: string, now = new Date()): string {
  const d = new Date(iso);
  const diffMin = Math.round((now.getTime() - d.getTime()) / 60000);
  if (diffMin >= 0 && diffMin < 60) {
    return diffMin <= 1 ? 'à l’instant' : `il y a ${diffMin} min`;
  }
  const startToday = new Date(now.getFullYear(), now.getMonth(), now.getDate()).getTime();
  const time = formatDate(iso, 'time');
  if (d.getTime() >= startToday) {
    return `Aujourd’hui ${time}`;
  }
  if (d.getTime() >= startToday - 86400000) {
    return `Hier ${time}`;
  }
  return formatDate(iso, 'short');
}

/** Section label for C-05: "Aujourd’hui", "Hier", "Lundi 14 décembre". */
export function dayLabel(iso: string, now = new Date()): string {
  const d = new Date(iso);
  const startToday = new Date(now.getFullYear(), now.getMonth(), now.getDate()).getTime();
  if (d.getTime() >= startToday) {
    return 'Aujourd’hui';
  }
  if (d.getTime() >= startToday - 86400000) {
    return 'Hier';
  }
  const s = d.toLocaleDateString('fr-FR', { weekday: 'long', day: 'numeric', month: 'long' });
  return s.charAt(0).toUpperCase() + s.slice(1);
}

export function longFrDate(d = new Date()): string {
  const s = d.toLocaleDateString('fr-FR', { weekday: 'long', day: 'numeric', month: 'long', year: 'numeric' });
  return s.charAt(0).toUpperCase() + s.slice(1);
}

/** "2027-01-15": the last day with a clearing file. UTC, like the business days of the switch. */
export function yesterdayUtc(now = new Date()): string {
  return new Date(now.getTime() - 86400000).toISOString().slice(0, 10);
}

export function txReference(id: string, prefix = 'TX'): string {
  return `${prefix}-${id.replace(/-/g, '').slice(0, 8).toUpperCase()}`;
}

export function uuid(): string {
  return crypto.randomUUID();
}

/** Temporary password shown once (demo only; the real one comes from POST /api/users). */
export function demoTempPassword(): string {
  const chars = 'ABCDEFGHJKLMNPQRSTUVWXYZabcdefghjkmnpqrstuvwxyz23456789';
  const pick = () => chars[Math.floor(Math.random() * chars.length)];
  return `Tmp-${Array.from({ length: 6 }, pick).join('')}7`;
}
