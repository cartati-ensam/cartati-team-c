import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { MerchantNames } from './merchant-names';

describe('MerchantNames (shop name instead of its id)', () => {
  const id = 'd37e0eed-d510-4386-af13-abc454540f2f';
  const url = `http://localhost:8080/api/acquirer/merchants/${id}/name`;
  let names: MerchantNames;
  let http: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
    names = TestBed.inject(MerchantNames);
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  it('asks once for a shop that appears on several lines, and leaves the other labels alone', () => {
    let out: string[] = [];
    names.fill([{ merchantName: id }, { merchantName: 'Recharge prépayée' }, { merchantName: id }])
      .subscribe((l) => (out = l.map((x) => x.merchantName)));
    http.expectOne(url).flush({ id, name: 'Boutique CARTATI' });
    expect(out).toEqual(['Boutique CARTATI', 'Recharge prépayée', 'Boutique CARTATI']);

    names.name(id).subscribe((n) => expect(n).toBe('Boutique CARTATI'));   // from the cache: no second call
  });

  it('shows "Commerçant" when the name cannot be read, and asks again next time', () => {
    let out = '';
    names.name(id).subscribe((n) => (out = n));
    http.expectOne(url).flush(null, { status: 503, statusText: 'Unavailable' });
    expect(out).toBe('Commerçant');

    names.name(id).subscribe((n) => (out = n));
    http.expectOne(url).flush({ id, name: 'Boutique CARTATI' });
    expect(out).toBe('Boutique CARTATI');
  });
});
