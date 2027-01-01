import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable, catchError, forkJoin, map, of, shareReplay, timeout } from 'rxjs';
import { environment } from '../../../environments/environment';

const UUID = /^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i;
/** Shown when the name cannot be read: never a technical id. */
const UNKNOWN = 'Commerçant';
/** A missing name must never hold back the history or a payment code. */
const MAX_WAIT_MS = 2000;

/**
 * Shop names (acquirer-service, P2 Mohamed): GET /api/acquirer/merchants/{id}/name. The bank only receives the
 * merchantId, so the app asks the acquirer. Each name is asked once per session; a failure is asked again next time.
 */
@Injectable({ providedIn: 'root' })
export class MerchantNames {
  private readonly http = inject(HttpClient);
  private readonly cache = new Map<string, Observable<string>>();

  /** The name of a merchant id; any other label ("Recharge prépayée"…) comes back unchanged. */
  name(label: string): Observable<string> {
    if (!UUID.test(label)) {
      return of(label);
    }
    let name$ = this.cache.get(label);
    if (!name$) {
      name$ = this.http.get<{ name: string }>(`${environment.gatewayBaseUrl}/api/acquirer/merchants/${label}/name`).pipe(
        timeout(MAX_WAIT_MS),
        map((r) => r.name || UNKNOWN),
        catchError(() => {
          this.cache.delete(label);
          return of(UNKNOWN);
        }),
        shareReplay(1)
      );
      this.cache.set(label, name$);
    }
    return name$;
  }

  /** The same lines with the shop name in place of the id; one call per shop, not per line. */
  fill<T extends { merchantName: string }>(lines: T[]): Observable<T[]> {
    if (!lines.length) {
      return of(lines);
    }
    return forkJoin(lines.map((line) => this.name(line.merchantName).pipe(map((merchantName) => ({ ...line, merchantName })))));
  }
}
