import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, TestRequest, provideHttpClientTesting } from '@angular/common/http/testing';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { yesterdayUtc } from '../../../core/format';
import { CurrentUser } from '../../../core/auth/current-user';
import { AdminApi, HttpAdminApi } from '../../../data/admin/admin.api';
import { ReconciliationComponent } from './reconciliation.component';

/** CFL-118: the page against a fake issuer-service, with the JSON of the contract. */
describe('Reconciliation report page', () => {
  const PAYMENT = 'aaaaaaaa-0000-4000-8000-000000000001';
  const REFUND = 'bbbbbbbb-0000-4000-8000-000000000002';
  let fixture: ComponentFixture<ReconciliationComponent>;
  let http: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting(), { provide: AdminApi, useClass: HttpAdminApi },
        { provide: CurrentUser, useValue: { load: () => undefined, initials: () => 'RA', name: () => 'Rachid Amrani', profile: () => null } }]
    });
    http = TestBed.inject(HttpTestingController);
    fixture = TestBed.createComponent(ReconciliationComponent);
    fixture.detectChanges();
  });

  afterEach(() => http.verify());

  const request = (date: string): TestRequest => http.expectOne(`http://localhost:8080/api/reconciliation/reports/${date}`);
  const report = (date: string, discrepancies: object[] = [], status = 'COMPLETED') =>
    ({ date, status, matchedCount: 42, mismatchCount: discrepancies.length, discrepancies });

  function text(): string {
    fixture.detectChanges();
    return (fixture.nativeElement as HTMLElement).textContent!.replace(/\s+/g, ' ');
  }

  function choose(date: string): void {
    const input = (fixture.nativeElement as HTMLElement).querySelector<HTMLInputElement>('input[type=date]')!;
    input.value = date;
    input.dispatchEvent(new Event('change'));
  }

  it('opens on yesterday (UTC) and lists its discrepancies', () => {
    request(yesterdayUtc()).flush(report(yesterdayUtc(), [
      { transactionId: PAYMENT, operationId: PAYMENT, type: 'CAPTURE', kind: 'AMOUNT_MISMATCH', clearingAmountMinor: 15000, issuerAmountMinor: 14000, status: 'OPEN' },
      { transactionId: PAYMENT, operationId: REFUND, type: 'REFUND', kind: 'MISSING_AT_ISSUER', clearingAmountMinor: 4000, status: 'OPEN' }
    ]));

    const page = text();
    ['Terminée', '42', 'Montants différents', '150,00 MAD', '140,00 MAD', 'Absente chez l’émetteur', 'RB-BBBBBBBB', 'du paiement TX-AAAAAAAA']
      .forEach((e) => expect(page).toContain(e));
    expect(page).toContain('40,00 MAD—Ouvert');      // no amount on the side where it is missing: not 0,00
  });

  it('says why a capture was not debited (CFL-160)', () => {
    request(yesterdayUtc()).flush(report(yesterdayUtc(), [
      { transactionId: PAYMENT, operationId: PAYMENT, type: 'CAPTURE', kind: 'MISSING_AT_ISSUER', clearingAmountMinor: 15000, refusalReason: 'RELEASED', status: 'OPEN' },
      { transactionId: PAYMENT, operationId: REFUND, type: 'REFUND', kind: 'MISSING_AT_ISSUER', clearingAmountMinor: 4000, status: 'OPEN' }
    ]));

    expect(text().match(/Raison : [^\d]*/g)).toEqual(['Raison : réservation expirée']);
  });

  it('another date replaces the list, and a late answer for the previous date is ignored', () => {
    const first = request(yesterdayUtc());
    choose('2026-01-15');

    expect(first.cancelled).toBeTrue();
    request('2026-01-15').flush(report('2026-01-15'));
    expect(text()).toContain('Aucun écart');
  });

  it('a day not reconciled yet is an information, not an error and not "no discrepancy"', () => {
    request(yesterdayUtc()).flush({ code: 'NOT_FOUND' }, { status: 404, statusText: 'Not Found' });

    expect(text()).toContain('Aucun rapport pour cette date');
    expect(text()).not.toContain('Aucun écart');
  });

  it('a failed day never looks like a day without discrepancy', () => {
    request(yesterdayUtc()).flush({ ...report(yesterdayUtc(), [], 'FAILED'), matchedCount: 0 });

    expect(text()).toContain('a échoué');
    expect(text()).not.toContain('Aucun écart');
  });

  it('any other error is shown', () => {
    request(yesterdayUtc()).flush({ detail: 'Service indisponible' }, { status: 503, statusText: 'Unavailable' });

    expect(text()).toContain('Service indisponible');
  });
});
