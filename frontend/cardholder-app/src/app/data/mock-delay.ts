import { Observable, of, throwError, timer } from 'rxjs';
import { delay, mergeMap } from 'rxjs/operators';

/** Simulated network latency for mock services (300 to 900 ms). */
export function mockDelay<T>(value: T, ms = 300 + Math.round(Math.random() * 600)): Observable<T> {
  return of(structuredClone(value)).pipe(delay(ms));
}

/** A mock error with the same shape as an HttpErrorResponse carrying an RFC 7807 body. */
export function mockError<T>(status: number, code: string, detail: string, ms = 500): Observable<T> {
  return timer(ms).pipe(mergeMap(() => throwError(() => ({ status, error: { code, detail, title: code } }))));
}
