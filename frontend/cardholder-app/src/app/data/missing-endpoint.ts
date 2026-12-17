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

/** Human message for any error coming out of a data service. */
export function errorMessage(err: unknown, fallback = 'Une erreur est survenue. Réessayez.'): string {
  if (err instanceof MissingEndpointError) {
    return err.message;
  }
  const e = err as { error?: { detail?: string; title?: string }; status?: number };
  if (e?.status === 0) {
    return 'Impossible de joindre la gateway (port 8080).';
  }
  return e?.error?.detail ?? e?.error?.title ?? fallback;
}
