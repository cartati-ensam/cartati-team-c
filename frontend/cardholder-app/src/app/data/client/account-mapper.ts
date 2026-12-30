import { Account, Cardholder } from '../../core/models/bank.model';
import { UserProfile } from '../../core/models/auth.model';

/** card-service CRD-01: GET /api/cardholders/me (and GET /api/cardholders/{id}). */
export interface BackendCardholder { id: string; userId: string; createdAt: string }

/**
 * issuer-service (P5 Btissam) AccountResponse: GET /api/issuer/accounts/{accountId} for the owner,
 * GET /api/issuer/accounts?ownerUserId= for an AGENT or ADMIN.
 * available = balance − hold (money reserved by a payment not captured yet).
 */
export interface BackendAccount {
  id: string;
  type: 'CHECKING' | 'PREPAID';
  status?: 'ACTIVE' | 'CLOSED';
  balanceMinor: number;
  holdMinor: number;
  availableMinor: number;
  currency: string;
}

/** The cardholder record (card-service) + the person (user-service: name, phone, status). */
export function toCardholder(holder: BackendCardholder, user: UserProfile): Cardholder {
  return {
    id: holder.id,
    userId: holder.userId,
    firstName: user.firstName,
    lastName: user.lastName,
    phoneNumber: user.phoneNumber,
    createdAt: holder.createdAt,
    status: user.status
  };
}

/** The issuer has no account number column: the app shows a short reference built from the id. */
export function accountNumber(id: string): string {
  return `CTI ${id.replace(/-/g, '').slice(0, 12).toUpperCase().replace(/(.{4})/g, '$1 ').trim()}`;
}

export function toAccount(account: BackendAccount, holderId: string): Account {
  return {
    id: account.id,
    holderId,
    type: account.type === 'PREPAID' ? 'PREPAYE' : 'COURANT',
    number: accountNumber(account.id),
    balanceMinor: account.balanceMinor,
    reservedMinor: account.holdMinor,
    status: account.status === 'CLOSED' ? 'FERME' : 'OUVERT'
  };
}
