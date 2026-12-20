import { Observable, throwError } from 'rxjs';

/**
 * Thrown by an HTTP service when the screen needs an endpoint that no backend exposes yet.
 * The id refers to a section of MISSING-ENDPOINTS.md at the root of the repo.
 */
export class MissingEndpointError extends Error {
  constructor(readonly endpointId: string, readonly endpoint: string) {
    super(`Endpoint manquant ${endpointId} : ${endpoint} (voir MISSING-ENDPOINTS.md)`);
    this.name = 'MissingEndpointError';
  }
}

export function missingEndpoint<T>(endpointId: string, endpoint: string): Observable<T> {
  return throwError(() => new MissingEndpointError(endpointId, endpoint));
}

/**
 * Codes (ProblemDetail property "code") whose message the app writes itself, because the backend detail is
 * technical. VALIDATION_ERROR is not here: its detail says which field is wrong.
 */
const CODE_MESSAGES: Record<string, string> = {
  MAX_BALANCE_EXCEEDED: 'Le solde de la carte prépayée dépasserait son plafond.',
  INSUFFICIENT_FUNDS: 'Solde insuffisant sur le compte source.',
  ACCOUNT_CLOSED: 'Ce compte est fermé.',
  CARD_NOT_ACTIVE: 'La carte doit être active (ni bloquée ni en opposition).',
  IDEMPOTENCY_KEY_REUSED: 'Cette demande a déjà été envoyée avec d\'autres données. Recommencez.',
  IDEMPOTENCY_CONFLICT: 'Cette demande a déjà été envoyée avec d\'autres données. Recommencez.',
  HOLD_PENDING: 'Un paiement de cette carte n\'est pas encore débité : la carte ne peut pas être clôturée maintenant. Réessayez plus tard.',
  ISSUER_UNAVAILABLE: 'La banque ne répond pas : la carte n\'est pas clôturée. Réessayez.',
  CARD_NOT_PREPAID: 'Seule une carte prépayée se clôture avec remboursement du solde.'
};

/** Human message for any error coming out of a data service. */
export function errorMessage(err: unknown, fallback = 'Une erreur est survenue. Réessayez.'): string {
  if (err instanceof MissingEndpointError) {
    return err.message;
  }
  const e = err as { error?: { detail?: string; title?: string; code?: string }; status?: number; message?: string };
  if (e?.status === 0) {
    return 'Impossible de joindre la gateway (port 8080).';
  }
  const code = e?.error?.code;
  if (code && CODE_MESSAGES[code]) {
    return CODE_MESSAGES[code];
  }
  if (err instanceof Error && !e?.status) {
    return err.message;   // thrown by a data service while mapping a response
  }
  return e?.error?.detail ?? e?.error?.title ?? fallback;
}
