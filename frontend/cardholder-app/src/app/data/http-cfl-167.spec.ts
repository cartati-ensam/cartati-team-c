import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { firstValueFrom } from 'rxjs';
import { signal } from '@angular/core';
import { AuthService } from '../core/auth/auth.service';
import { HttpAgentApi } from './agent/agent.api';
import { HttpClientApi } from './client/client.api';

/** CFL-167: the e-code and the card details against a fake card-service. The e-code travels in a body, never a URL. */
describe('card details behind the e-code (CFL-167)', () => {
  const api = 'http://localhost:8080/api';
  let client: HttpClientApi;
  let agent: HttpAgentApi;
  let http: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [HttpClientApi, HttpAgentApi, provideHttpClient(), provideHttpClientTesting(),
        { provide: AuthService, useValue: { session: signal({ userId: 'u1' }) } }]
    });
    client = TestBed.inject(HttpClientApi);
    agent = TestBed.inject(HttpAgentApi);
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  it('reads the e-code status of the logged-in holder', async () => {
    const status = firstValueFrom(client.ecodeStatus());
    http.expectOne({ method: 'GET', url: `${api}/cardholders/me/ecode` }).flush({ set: true, locked: false });
    expect(await status).toEqual({ set: true, locked: false });
  });

  it('creates the e-code with a PUT body', async () => {
    const done = firstValueFrom(client.createEcode('482916'));
    const req = http.expectOne({ method: 'PUT', url: `${api}/cardholders/me/ecode` });
    expect(req.request.body).toEqual({ code: '482916' });
    req.flush(null, { status: 204, statusText: 'No Content' });
    await done;
  });

  it('asks for the card details with the e-code in the POST body, not in the URL', async () => {
    const details = firstValueFrom(client.cardDetails('c1', '482916'));
    const req = http.expectOne({ method: 'POST', url: `${api}/cards/c1/details` });
    expect(req.request.urlWithParams).not.toContain('482916');
    expect(req.request.body).toEqual({ code: '482916' });
    req.flush({ cardId: 'c1', pan: '4970101234565678', expiry: '12/29', cvv: '417', cvvAvailable: true });
    expect((await details).cvv).toBe('417');
  });

  it('lets the agent reset a holder\'s e-code', async () => {
    const done = firstValueFrom(agent.resetEcode('h1'));
    http.expectOne({ method: 'DELETE', url: `${api}/cardholders/h1/ecode` }).flush(null, { status: 204, statusText: 'No Content' });
    await done;
  });
});
