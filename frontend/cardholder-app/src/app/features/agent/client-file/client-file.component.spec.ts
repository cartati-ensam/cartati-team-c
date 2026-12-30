import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { of } from 'rxjs';
import { Account, Card } from '../../../core/models/bank.model';
import { AgentApi, ClientFile } from '../../../data/agent/agent.api';
import { provideData } from '../../../data/data.providers';
import { ClientFileComponent } from './client-file.component';

/** The accounts block of the client file: real accounts, "none" and "could not be read" are three different things. */
describe('ClientFileComponent — comptes du client', () => {
  const account = (id: string, balanceMinor: number): Account =>
    ({ id, holderId: 'h1', type: 'COURANT', number: `CTI ${id}`, balanceMinor, reservedMinor: 0, status: 'OUVERT' });
  const card = { id: 'c1', holderId: 'h1', accountId: 'linked', productType: 'CLASSIC', maskedPan: '497010******1597',
    expiryMonth: 12, expiryYear: 2029, status: 'ACTIVE' } as unknown as Card;

  function render(part: Partial<ClientFile>) {
    const file = { holder: { id: 'h1', userId: 'u1', firstName: 'Amina', lastName: 'Alaoui', phoneNumber: '0612345678',
      createdAt: '2026-12-30T10:00:00Z', status: 'ACTIVE' }, accounts: [], cards: [card], ...part } as ClientFile;
    TestBed.configureTestingModule({ providers: [provideRouter([]), provideData(true)] });
    spyOn(TestBed.inject(AgentApi), 'clientFile').and.returnValue(of(file));
    const fixture = TestBed.createComponent(ClientFileComponent);
    fixture.componentRef.setInput('id', 'h1');
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;
    const button = (label: string) => Array.from(el.querySelectorAll('button')).find((b) => b.textContent?.includes(label));
    return { fixture, el, button };
  }

  it('shows the accounts and deposits first on the account of the card', () => {
    const { fixture, el, button } = render({ accounts: [account('empty', 0), account('linked', 500000)] });

    expect(el.textContent).toContain('Carte •••• 1597');
    expect(el.textContent).toContain('Aucune carte liée à ce compte');
    expect(button('Ouvrir un compte courant')).toBeUndefined();

    expect(button("Déposer de l'argent")!.disabled).toBeFalse();
    button("Déposer de l'argent")!.click();
    fixture.detectChanges();
    expect(el.querySelector('select')!.value).toBe('linked');
  });

  it('offers to open an account only when the client has none', () => {
    const { button } = render({ accounts: [], cards: [] });
    expect(button('Ouvrir un compte courant')).toBeDefined();
    expect(button("Déposer de l'argent")!.disabled).toBeTrue();
  });

  it('never offers to open an account when the accounts could not be read', () => {
    const { el, button } = render({ accounts: [], accountsError: 'Service indisponible' });
    expect(el.textContent).toContain('Comptes indisponibles');
    expect(button('Ouvrir un compte')).toBeUndefined();
    expect(button('Réessayer')).toBeDefined();
  });
});
