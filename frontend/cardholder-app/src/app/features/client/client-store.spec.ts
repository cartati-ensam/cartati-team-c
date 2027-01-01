import { signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { of } from 'rxjs';
import { AuthService } from '../../core/auth/auth.service';
import { Account, Card } from '../../core/models/bank.model';
import { ClientApi } from '../../data/client/client.api';
import { cardMeta } from '../../shared/ui/card-visual/card-visual.component';
import { ClientStore } from './client-store';

describe('ClientStore (balance on the prepaid card)', () => {
  // as card-service sends it: no balance
  const prepaid = { id: 'c1', holderId: 'h1', productType: 'PREPAID', status: 'ACTIVE', accountId: 'a1' } as Card;
  const classic = { ...prepaid, id: 'c2', productType: 'CLASSIC', accountId: 'a2' } as Card;
  let accounts: Partial<Account>[];
  let store: ClientStore;

  beforeEach(() => {
    accounts = [{ id: 'a1', type: 'PREPAYE', balanceMinor: 490_000, reservedMinor: 0 }, { id: 'a2', type: 'COURANT', balanceMinor: 8_750, reservedMinor: 0 }];
    TestBed.configureTestingModule({ providers: [
      { provide: AuthService, useValue: { session: signal({ userId: 'u1' }) } },
      { provide: ClientApi, useValue: { me: () => of({ id: 'h1' }), cards: () => of([prepaid, classic]), accounts: () => of(accounts) } }
    ] });
    store = TestBed.inject(ClientStore);
  });

  it('takes the balance from the account of the card, also after a full reload', () => {
    store.load().subscribe();
    expect(cardMeta(store.card('c1')!)).toEqual({ label: 'Solde', value: '4 900,00 MAD' });
    expect(store.card('c2')!.balanceMinor).toBeUndefined();

    accounts = [{ id: 'a1', type: 'PREPAYE', balanceMinor: 490_000, reservedMinor: 5_000 }];
    store.load(true).subscribe();
    expect(cardMeta(store.card('c1')!).value).toBe('4 850,00 MAD');   // money on hold is not available

    store.patchCard({ ...prepaid, status: 'BLOCKED' });               // the answer of a block has no balance either
    expect(cardMeta(store.card('c1')!).value).toBe('4 850,00 MAD');
  });

  it('shows a dash, never 0,00, when the balance is unknown', () => {
    expect(cardMeta(prepaid).value).toBe('—');
  });
});
