import { Injectable, computed, effect, inject, signal } from '@angular/core';
import { Observable, catchError, forkJoin, map, of, switchMap, tap } from 'rxjs';
import { AuthService } from '../../core/auth/auth.service';
import { Account, Card, Cardholder, effectiveStatus } from '../../core/models/bank.model';
import { ClientApi } from '../../data/client/client.api';
import { errorMessage } from '../../data/missing-endpoint';

/**
 * What every cardholder screen shares: the holder, their accounts and cards.
 * Loaded once, refreshed each time the home screen (C-01) is shown and patched after each card action.
 */
@Injectable({ providedIn: 'root' })
export class ClientStore {
  private readonly api = inject(ClientApi);
  private readonly auth = inject(AuthService);

  readonly holder = signal<Cardholder | null>(null);
  readonly accounts = signal<Account[] | null>(null);
  private readonly rawCards = signal<Card[] | null>(null);
  /** card-service does not know the money: the balance of a prepaid card is the one of its account (issuer-service). */
  readonly cards = computed(() => {
    const accounts = this.accounts();
    return this.rawCards()?.map((card) => {
      const account = card.productType === 'PREPAID' ? accounts?.find((a) => a.id === card.accountId) : undefined;
      return account ? { ...card, balanceMinor: account.balanceMinor - account.reservedMinor } : card;
    }) ?? null;
  });
  readonly error = signal<string | null>(null);
  readonly accountsError = signal<string | null>(null);
  readonly loading = signal(false);

  readonly courant = computed(() => this.accounts()?.find((a) => a.type === 'COURANT') ?? null);
  readonly prepaidAccount = computed(() => this.accounts()?.find((a) => a.type === 'PREPAYE') ?? null);
  /** Cards the holder can still use or see (closed ones are hidden from the carousel). */
  readonly visibleCards = computed(() => (this.cards() ?? []).filter((c) => c.status !== 'CLOSED'));
  readonly walletCards = computed(() => (this.cards() ?? []).filter((c) => c.walletToken && c.status !== 'CLOSED'));
  readonly activeCards = computed(() => (this.cards() ?? []).filter((c) => effectiveStatus(c) === 'ACTIVE'));

  private loadedFor: string | null = null;

  constructor() {
    effect(() => {
      if (!this.auth.session()) {
        this.loadedFor = null;
        this.holder.set(null);
        this.accounts.set(null);
        this.rawCards.set(null);
      }
    }, { allowSignalWrites: true });
  }

  /** Loads once per session; force = read again (home screen, pull-to-refresh). */
  load(force = false): Observable<void> {
    const userId = this.auth.session()?.userId ?? null;
    if (!userId) {
      return of(undefined);
    }
    if (!force && this.loadedFor === userId && this.cards()) {
      return of(undefined);
    }
    this.loadedFor = userId;
    this.loading.set(true);
    this.error.set(null);
    const holder$ = force || !this.holder() ? this.api.me().pipe(tap((h) => this.holder.set(h))) : of(this.holder() as Cardholder);
    return holder$.pipe(
      switchMap((h) => forkJoin({
        cards: this.api.cards(h.id),
        // Accounts (ISS-02) may be missing in HTTP mode: the screens still work without them.
        accounts: this.api.accounts(h.id).pipe(
          tap({ next: () => this.accountsError.set(null) }),
          map((a): Account[] | null => a),
          catchError((e) => {
            this.accountsError.set(errorMessage(e));
            return of(null);
          })
        )
      })),
      tap({
        next: ({ cards, accounts }) => {
          this.rawCards.set(cards);
          this.accounts.set(accounts);
          this.loading.set(false);
        },
        error: (e) => {
          this.loading.set(false);
          this.loadedFor = null;
          this.error.set(errorMessage(e));
        }
      }),
      map(() => undefined)
    );
  }

  /** Fire-and-forget load used by screens. */
  ensure(): void {
    this.load().subscribe({ error: () => undefined });
  }

  patchCard(card: Card): void {
    this.rawCards.update((list) => list ? list.map((c) => (c.id === card.id ? card : c)) : list);
  }

  addCard(card: Card): void {
    this.rawCards.update((list) => [...(list ?? []), card]);
  }

  patchAccount(account: Account): void {
    this.accounts.update((list) => list ? list.map((a) => (a.id === account.id ? account : a)) : list);
  }

  card(id: string): Card | undefined {
    return this.cards()?.find((c) => c.id === id);
  }
}
