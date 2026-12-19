import { Injectable, inject } from '@angular/core';
import { AuthService } from '../../core/auth/auth.service';

/** What the phone keeps for a card in its wallet (CFL-133). Never the card number. */
export interface WalletEntry {
  /** fraud-service token: the QR code carries it instead of the card number. */
  token: string;
  /** Random secret made here, sent once to card-service: the HMAC key of every cryptogram. Never in the QR code. */
  deviceId: string;
  expiresAt: string;
}

/** QR text read by the merchant terminal (CFL-134): CTI2.<token>.<nonce>.<cryptogram>. */
export const WALLET_QR_PREFIX = 'CTI2';

/**
 * The wallet keys of the logged-in user, in this browser or phone only (localStorage, one entry per card).
 * Kept per user: someone else logging in on the same device does not see them.
 */
@Injectable({ providedIn: 'root' })
export class WalletKeys {
  private readonly auth = inject(AuthService);

  get(cardId: string): WalletEntry | null {
    return this.all()[cardId] ?? null;
  }

  put(cardId: string, entry: WalletEntry): void {
    this.save({ ...this.all(), [cardId]: entry });
  }

  remove(cardId: string): void {
    const all = this.all();
    delete all[cardId];
    this.save(all);
  }

  private key(): string | null {
    const userId = this.auth.session()?.userId;
    return userId ? `cartati.wallet.${userId}` : null;
  }

  private all(): Record<string, WalletEntry> {
    const key = this.key();
    if (!key) return {};
    try {
      return JSON.parse(localStorage.getItem(key) ?? '{}') as Record<string, WalletEntry>;
    } catch {
      return {};
    }
  }

  private save(all: Record<string, WalletEntry>): void {
    const key = this.key();
    if (key) localStorage.setItem(key, JSON.stringify(all));
  }
}

/** 32 random bytes in base64url (43 characters): unguessable, as card-service requires (32 to 128 characters). */
export function newDeviceId(): string {
  const bytes = crypto.getRandomValues(new Uint8Array(32));
  return btoa(String.fromCharCode(...bytes)).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

/**
 * The rule of fraud-service (P4 Safia, CryptogramVerifier): HMAC-SHA256(key = deviceId, message = token + ":" + nonce),
 * in lowercase hexadecimal. A nonce is used once: fraud-service refuses it the second time (anti-replay, CFL-132).
 */
export async function cryptogram(deviceId: string, token: string, nonce: string): Promise<string> {
  const enc = new TextEncoder();
  const key = await crypto.subtle.importKey('raw', enc.encode(deviceId), { name: 'HMAC', hash: 'SHA-256' }, false, ['sign']);
  const mac = new Uint8Array(await crypto.subtle.sign('HMAC', key, enc.encode(`${token}:${nonce}`)));
  return Array.from(mac, (b) => b.toString(16).padStart(2, '0')).join('');
}
