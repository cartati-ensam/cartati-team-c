import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { AuthService } from '../../core/auth/auth.service';
import { CardLimits } from '../../core/models/bank.model';
import { Page, HttpClientApi } from '../client/client.api';
import { AgentStats, ClientFile, ClientRow, HttpAgentApi } from './agent.api';

/** CFL-155: the agent search and counters, and the limit bounds, against a fake card-service. */
describe('card-service calls of CFL-155', () => {
  const api = 'http://localhost:8080/api';
  let agent: HttpAgentApi;
  let client: HttpClientApi;
  let http: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [HttpAgentApi, HttpClientApi, provideHttpClient(), provideHttpClientTesting(),
        { provide: AuthService, useValue: { session: signal({ userId: 'u1' }) } }]
    });
    agent = TestBed.inject(HttpAgentApi);
    client = TestBed.inject(HttpClientApi);
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  const row = (id: string, userId: string, firstName: string | null) => ({
    id, userId, firstName, lastName: firstName ? 'Alaoui' : null, phoneNumber: firstName ? '0612345678' : null,
    cardsCount: 1, maskedPans: ['497010******1234'], latestCardAt: '2026-12-10T10:00:00Z', createdAt: '2026-12-01T09:00:00Z'
  });

  it('search() maps the card-service page, reads each status from user-service and filters on it', () => {
    let page: Page<ClientRow> | undefined;
    agent.search(' amina ', 'BLOCKED', 0, 20).subscribe((p) => (page = p));

    http.expectOne((r) => r.url === `${api}/cardholders` && r.params.get('q') === 'amina'
      && r.params.get('page') === '0' && r.params.get('size') === '20')
      .flush({ content: [row('h1', 'u1', 'Amina'), row('h2', 'u2', null)], page: 0, size: 20, totalElements: 2, totalPages: 1 });
    http.expectOne(`${api}/users/u1`).flush({ id: 'u1', firstName: 'Amina', lastName: 'Alaoui', phoneNumber: '0612345678', status: 'ACTIVE' });
    http.expectOne(`${api}/users/u2`).flush({ id: 'u2', firstName: 'Old', lastName: 'Holder', phoneNumber: '0700000000', status: 'BLOCKED' });

    expect(page?.number).toBe(0);
    expect(page?.content.length).toBe(1);
    const only = page!.content[0];
    expect(only.holder.id).toBe('h2');
    expect(only.holder.firstName).toBe('Old');          // no copy in card-service: the user-service name
    expect(only.holder.status).toBe('BLOCKED');
    expect(only.cardCount).toBe(1);
    expect(only.lastAction).toContain('Carte émise');
  });

  function openFile(): () => ClientFile | undefined {
    let file: ClientFile | undefined;
    agent.clientFile('h1').subscribe((f) => (file = f));
    http.expectOne(`${api}/cardholders/h1`).flush({ id: 'h1', userId: 'u1', createdAt: '2026-12-01T09:00:00Z' });
    http.expectOne(`${api}/cardholders/h1/cards`).flush([{ id: 'c1', accountId: 'a1', maskedPan: '497010******1234' }]);
    http.expectOne(`${api}/users/u1`).flush({ id: 'u1', firstName: 'Amina', lastName: 'Alaoui', phoneNumber: '0612345678', status: 'ACTIVE' });
    return () => file;
  }
  const accountsCall = () => http.expectOne((r) => r.url === `${api}/issuer/accounts` && r.params.get('ownerUserId') === 'u1');

  it('clientFile() loads the real accounts of the client, by users.id', () => {
    const file = openFile();
    accountsCall().flush([
      { id: 'a1', type: 'CHECKING', status: 'ACTIVE', balanceMinor: 500000, holdMinor: 129900, availableMinor: 370100, currency: 'MAD' },
      { id: 'a2', type: 'PREPAID', status: 'CLOSED', balanceMinor: 0, holdMinor: 0, availableMinor: 0, currency: 'MAD' }
    ]);
    expect(file()?.accounts.map((a) => [a.id, a.type, a.status, a.balanceMinor, a.reservedMinor]))
      .toEqual([['a1', 'COURANT', 'OUVERT', 500000, 129900], ['a2', 'PREPAYE', 'FERME', 0, 0]]);
    expect(file()?.accountsError).toBeUndefined();
  });

  it('clientFile() still opens when the accounts cannot be read, and says so', () => {
    const file = openFile();
    accountsCall().flush({ code: 'INTERNAL_ERROR', detail: 'Erreur interne' }, { status: 500, statusText: 'Error' });
    expect(file()?.cards.length).toBe(1);
    expect(file()?.accounts).toEqual([]);
    expect(file()?.accountsError).toBeTruthy();
  });

  it('stats() reads GET /api/cardholders/stats', () => {
    let stats: AgentStats | undefined;
    agent.stats().subscribe((s) => (stats = s));
    http.expectOne(`${api}/cardholders/stats`).flush({ clients: 3, createdThisMonth: 1, cardsIssuedThisMonth: 2, opposedCards: 0 });
    expect(stats?.cardsIssuedThisMonth).toBe(2);
  });

  it('limits() turns the card-service bounds into the slider bounds', () => {
    let limits: CardLimits | undefined;
    client.limits('c1').subscribe((l) => (limits = l));
    http.expectOne(`${api}/cards/c1/limits`).flush({ cardId: 'c1', dailyLimitMinor: 500000, monthlyLimitMinor: 2000000,
      bounds: { dailyMinMinor: 10000, dailyMaxMinor: 5000000, monthlyMinMinor: 20000, monthlyMaxMinor: 20000000 } });
    http.expectOne(`${api}/issuer/cards/c1/usage`).flush({ cardId: 'c1', spentTodayMinor: 12000, spentThisMonthMinor: 84500 });
    expect(limits?.bounds).toEqual({ dailyMin: 10000, dailyMax: 5000000, monthlyMin: 20000, monthlyMax: 20000000 });
    expect(limits?.usage).toEqual({ todayMinor: 12000, monthMinor: 84500 });
  });

  it('limits() still answers, without usage, when the issuer does not know the card yet (ISS-05 404)', () => {
    let limits: CardLimits | undefined;
    client.limits('c1').subscribe((l) => (limits = l));
    http.expectOne(`${api}/cards/c1/limits`).flush({ cardId: 'c1', dailyLimitMinor: 500000, monthlyLimitMinor: 2000000 });
    http.expectOne(`${api}/issuer/cards/c1/usage`).flush({ code: 'NOT_FOUND' }, { status: 404, statusText: 'Not Found' });
    expect(limits?.dailyLimitMinor).toBe(500000);
    expect(limits?.usage).toBeUndefined();
  });

  it('closePrepaidCard() posts the target account, or nothing for cash (CFL-123)', () => {
    const closed = { card: { id: 'c1', status: 'CLOSED' }, paidOutMinor: 12345, payout: 'TRANSFER', targetAccountId: 'a2', closedAt: '2026-12-20T16:00:00Z' };
    let paid: number | undefined;
    agent.closePrepaidCard('c1', 'a2').subscribe((r) => (paid = r.paidOutMinor));
    const transfer = http.expectOne(`${api}/cards/c1/close`);
    expect(transfer.request.method).toBe('POST');
    expect(transfer.request.body).toEqual({ targetAccountId: 'a2' });
    transfer.flush(closed);
    expect(paid).toBe(12345);

    agent.closePrepaidCard('c1').subscribe();
    const cash = http.expectOne(`${api}/cards/c1/close`);
    expect(cash.request.body).toEqual({});
    cash.flush({ ...closed, payout: 'CASH', targetAccountId: undefined });
  });
});
