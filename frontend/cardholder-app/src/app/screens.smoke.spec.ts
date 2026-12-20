import { Type } from '@angular/core';
import { TestBed, discardPeriodicTasks, fakeAsync, flush, tick } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { provideIonicAngular } from '@ionic/angular/standalone';
import { Role } from './core/models/auth.model';
import { provideData } from './data/data.providers';
import { MockBank } from './data/mock-bank';
import { UserFileComponent } from './features/admin/user-file/user-file.component';
import { NewStaffComponent } from './features/admin/new-staff/new-staff.component';
import { ReconciliationComponent } from './features/admin/reconciliation/reconciliation.component';
import { UsersComponent } from './features/admin/users/users.component';
import { AgentDashboardComponent } from './features/agent/agent-dashboard/agent-dashboard.component';
import { ClientFileComponent } from './features/agent/client-file/client-file.component';
import { ClientsComponent } from './features/agent/clients/clients.component';
import { NewClientComponent } from './features/agent/new-client/new-client.component';
import { ErrorPageComponent } from './features/auth/error-page/error-page.component';
import { FirstLoginComponent } from './features/auth/first-login/first-login.component';
import { LoginComponent } from './features/auth/login/login.component';
import { CardDetailComponent } from './features/client/card-detail/card-detail.component';
import { CardsComponent } from './features/client/cards/cards.component';
import { HomeComponent } from './features/client/home/home.component';
import { LimitsComponent } from './features/client/limits/limits.component';
import { OperationDetailComponent } from './features/client/operation-detail/operation-detail.component';
import { OperationsComponent } from './features/client/operations/operations.component';
import { OtpComponent } from './features/client/otp/otp.component';
import { ProfileComponent } from './features/client/profile/profile.component';
import { TopupComponent } from './features/client/topup/topup.component';
import { RevealHandoff, VirtualNewComponent } from './features/client/virtual-new/virtual-new.component';
import { VirtualRevealComponent } from './features/client/virtual-reveal/virtual-reveal.component';
import { WalletQrComponent } from './features/client/wallet-qr/wallet-qr.component';
import { WalletComponent } from './features/client/wallet/wallet.component';
import { BankShellComponent } from './shared/ui/bank-shell/bank-shell.component';
import { ClientShellComponent } from './shared/ui/client-shell/client-shell.component';

const SALMA = 'a11ce000-0000-4000-8000-000000000010';
const AGENT = 'a11ce000-0000-4000-8000-000000000003';
const ADMIN = 'a11ce000-0000-4000-8000-000000000001';
const LOCKED = 'a11ce000-0000-4000-8000-000000000014';
const CLASSIC = 'ca4d1000-0000-4000-8000-000000000001';
const PREPAID = 'ca4d1000-0000-4000-8000-000000000002';
const SALMA_HOLDER = 'b01de000-0000-4000-8000-000000000010';

/** Every routed screen renders with the mock data (useMocks = true) and shows its key content. */
describe('Screens smoke test (mock data)', () => {
  function session(userId: string | null, role: Role = 'CLIENT'): void {
    if (userId) {
      sessionStorage.setItem('cartati.bank.session', JSON.stringify({ token: 't', userId, role, expiresAt: Date.now() + 3600000, passwordChangeRequired: false }));
    } else {
      sessionStorage.removeItem('cartati.bank.session');
    }
  }

  afterEach(() => sessionStorage.removeItem('cartati.bank.session'));

  function render<T>(type: Type<T>, inputs: Record<string, unknown> = {}): string {
    const fixture = TestBed.createComponent(type);
    Object.entries(inputs).forEach(([k, v]) => fixture.componentRef.setInput(k, v));
    fixture.detectChanges();
    tick(3000);
    fixture.detectChanges();
    tick(3000);
    fixture.detectChanges();
    const text = (fixture.nativeElement as HTMLElement).textContent ?? '';
    fixture.destroy();
    return text;
  }

  type Case = [string, Type<unknown>, Record<string, unknown>, string[], string | null, Role?, ((bank: MockBank) => void)?];
  const cases: Case[] = [
    ['S-01 connexion', LoginComponent, {}, ['Connexion', 'Comptes de démonstration', 'Ma banque'], null],
    ['S-02 première connexion', FirstLoginComponent, {}, ['10 caractères minimum'], SALMA],
    ['S-05 403', ErrorPageComponent, { kind: '403' }, ['Accès refusé'], null],
    ['S-05 404', ErrorPageComponent, { kind: '404' }, ['Page introuvable'], null],
    ['X-TabBar (client shell)', ClientShellComponent, {}, [], SALMA],
    ['C-01 accueil', HomeComponent, {}, ['Salma Alaoui', 'Solde disponible', '11 245,44', "en cours d'autorisation", 'Mes cartes', 'TechStore Casablanca'], SALMA],
    ['C-02 cartes', CardsComponent, {}, ['Mes cartes', 'Classique', 'Prépayée', 'Virtuelles', 'Portefeuille', 'Bloquée', 'Expirée'], SALMA],
    ['C-03 carte', CardDetailComponent, { id: CLASSIC }, ['Bloquer temporairement', 'Plafonds', 'Zone de danger', 'SALMA ALAOUI', '1 200 / 5 000 MAD'], SALMA],
    ['C-04 plafonds', LimitsComponent, { id: CLASSIC }, ['Plafond journalier', 'Plafond mensuel', 'max autorisé par la banque', 'Plafond dépassé'], SALMA],
    ['C-05 opérations', OperationsComponent, {}, ['Opérations', 'Aujourd’hui', 'Refusée · Plafond dépassé', 'Paiements'], SALMA],
    ['C-07 OTP', OtpComponent, {}, ['Confirmer un paiement', '123 456', 'TechStore Casablanca', 'Je ne reconnais pas ce paiement'], SALMA],
    ['C-08 carte virtuelle', VirtualNewComponent, {}, ['Nouvelle carte virtuelle', 'Usage unique', '6 heures'], SALMA],
    ['C-09 révélation', VirtualRevealComponent, {}, ['Votre carte virtuelle', 'Visible encore', 'CVV', 'ne seront plus affichées'], SALMA,
      'CLIENT', () => TestBed.inject(RevealHandoff).put({ card: TestBed.inject(MockBank).card(CLASSIC)!, pan: '4970101234567890', cvv: '318', expiry: '17/12 20:30' })],
    ['C-10 recharger', TopupComponent, { id: PREPAID }, ['Recharger', 'Solde actuel', 'Solde maximum (niveau vérifié)', '5 000,00 MAD'], SALMA],
    ['C-11 portefeuille', WalletComponent, {}, ['Portefeuille', 'Jeton •••• 7Q2F', 'Payer'], SALMA],
    ['C-11b QR', WalletQrComponent, { id: CLASSIC }, ['Payer par QR', 'Nouveau code dans', 'Jeton •••• 7Q2F'], SALMA],
    ['C-12 profil', ProfileComponent, {}, ['Profil', 'Salma Alaoui', '06 12 34 56 78', 'Changer le mot de passe', 'Se déconnecter'], SALMA],
    ['X-SideBank (agent)', BankShellComponent, {}, [], AGENT, 'AGENT'],
    ['G-01 tableau de bord', AgentDashboardComponent, {}, ['Bonjour Youssef', 'Rechercher un client', 'Mes clients', 'Clients récents'], AGENT, 'AGENT'],
    ['G-02 clients', ClientsComponent, {}, ['Clients', 'Salma Alaoui', 'Verrouillé', 'clients affichés sur'], AGENT, 'AGENT'],
    ['G-03 nouveau client', NewClientComponent, {}, ['Identité du client', 'Première carte', 'Récapitulatif'], AGENT, 'AGENT'],
    ['G-04 fiche client', ClientFileComponent, { id: SALMA_HOLDER }, ['Salma Alaoui', 'Compte courant', 'Cartes', "Déposer de l'argent", 'Émettre une carte', '497010******1234'], AGENT, 'AGENT'],
    ['D-01 utilisateurs', UsersComponent, {}, ['Utilisateurs', 'Comptes verrouillés', 'Rachid Amrani', 'AGENT'], ADMIN, 'ADMIN'],
    ['D-02 créer agent', NewStaffComponent, {}, ['Créer un agent ou un admin', 'Qui peut créer qui ?'], ADMIN, 'ADMIN'],
    ['D-03 fiche utilisateur', UserFileComponent, { id: LOCKED }, ['Salim Berrada', 'Verrouillé', '5 / 5', 'Déverrouiller', 'Réinitialiser le mot de passe'], ADMIN, 'ADMIN'],
    ['D-04 réconciliation', ReconciliationComponent, {}, ['Réconciliation', '128', 'Montants différents', 'Raison : montant supérieur au montant autorisé', 'Absente de la compensation', 'Absente chez l’émetteur'], ADMIN, 'ADMIN']
  ];

  for (const [name, type, inputs, expected, userId, role, setup] of cases) {
    it(`renders ${name}`, fakeAsync(() => {
      session(userId, role ?? 'CLIENT');
      TestBed.configureTestingModule({ providers: [provideRouter([]), provideIonicAngular(), provideData(true)] });
      setup?.(TestBed.inject(MockBank));
      const text = render(type, inputs);
      expect(text).toEqual(jasmine.any(String));
      expected.forEach((e) => expect(text).toContain(e));
      flush();
      discardPeriodicTasks();
    }));
  }

  it('renders C-06 détail opération with linked refunds', fakeAsync(() => {
    session(SALMA);
    TestBed.configureTestingModule({ providers: [provideRouter([]), provideIonicAngular(), provideData(true)] });
    const op = TestBed.inject(MockBank).operations.find((o) => o.refunds?.length);
    const text = render(OperationDetailComponent, { id: op!.id });
    ['Librairie Al Kitab', 'Remboursements liés', 'RF-2C1D4E8B', 'Je ne reconnais pas cette opération'].forEach((e) => expect(text).toContain(e));
    flush();
    discardPeriodicTasks();
  }));
});
