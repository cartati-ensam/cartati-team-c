/** user-service (platform, P7 Mouad). Roles of the bank: ADMIN, AGENT, CLIENT. */
export type Role = 'ADMIN' | 'AGENT' | 'CLIENT';

/** POST /api/auth/login body (LoginRequest). */
export interface LoginRequest {
  phoneNumber: string;
  password: string;
}

/** POST /api/auth/login response (LoginResponse). */
export interface LoginResponse {
  accessToken: string;
  tokenType: string;
  expiresIn: number;
  userId: string;
  role: Role;
  passwordChangeRequired: boolean;
}

/** POST /api/auth/change-password body (ChangePasswordRequest). */
export interface ChangePasswordRequest {
  currentPassword: string;
  newPassword: string;
}

/** UserResponse (GET /api/users/me, /api/users/{id}). status is ACTIVE | BLOCKED in user-service today. */
export interface UserProfile {
  id: string;
  phoneNumber: string;
  firstName: string;
  lastName: string;
  email?: string;
  nationalId?: string;
  role: Role;
  status: 'ACTIVE' | 'BLOCKED';
  mustChangePassword: boolean;
  createdAt: string;
  /** Not in UserResponse yet (MISSING-ENDPOINT USR-04). */
  lastLoginAt?: string;
  failedAttempts?: number;
  lockedAt?: string;
  createdBy?: string;
}

export interface Session {
  token: string;
  userId: string;
  role: Role;
  expiresAt: number;
  passwordChangeRequired: boolean;
}

/** Display status: a BLOCKED user with lockedAt was locked by 5 failed logins ("Verrouillé"). */
export type UserDisplayStatus = 'ACTIF' | 'BLOQUE' | 'VERROUILLE';

export function displayStatus(u: Pick<UserProfile, 'status' | 'lockedAt'>): UserDisplayStatus {
  if (u.status === 'ACTIVE') {
    return 'ACTIF';
  }
  return u.lockedAt ? 'VERROUILLE' : 'BLOQUE';
}

export const USER_STATUS_META: Record<UserDisplayStatus, { label: string; badge: string }> = {
  ACTIF: { label: 'Actif', badge: 'b-card-act' },
  BLOQUE: { label: 'Bloqué', badge: 'b-card-blo' },
  VERROUILLE: { label: 'Verrouillé', badge: 'b-card-opp' }
};

export function fullName(u: Pick<UserProfile, 'firstName' | 'lastName'>): string {
  return `${u.firstName} ${u.lastName}`.trim();
}

export function initials(name: string): string {
  return name.split(/\s+/).filter(Boolean).map((w) => w[0]).join('').slice(0, 2).toUpperCase();
}

/** "0612345678" -> "06 12 34 56 78" */
export function formatPhone(phone: string): string {
  return phone.replace(/\D/g, '').replace(/(\d{2})(?=\d)/g, '$1 ').trim();
}
