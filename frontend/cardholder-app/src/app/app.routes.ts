import { inject } from '@angular/core';
import { CanActivateFn, Router, Routes } from '@angular/router';
import { AuthService } from './core/auth/auth.service';
import { firstLoginGuard, roleGuard } from './core/auth/guards';

/** "/" sends each role to its home: CLIENT /accueil, AGENT /agent, ADMIN /admin/utilisateurs. */
const homeRedirect: CanActivateFn = () => {
  const auth = inject(AuthService);
  return inject(Router).createUrlTree([auth.homeFor(auth.role())]);
};

const client = () => import('./shared/ui/client-shell/client-shell.component').then((m) => m.ClientShellComponent);
const bank = () => import('./shared/ui/bank-shell/bank-shell.component').then((m) => m.BankShellComponent);

export const routes: Routes = [
  { path: '', pathMatch: 'full', canActivate: [homeRedirect], children: [] },

  // Auth (S-01 … S-05)
  { path: 'login', loadComponent: () => import('./features/auth/login/login.component').then((m) => m.LoginComponent), title: 'Connexion · CARTATI' },
  { path: 'premiere-connexion', canActivate: [firstLoginGuard], loadComponent: () => import('./features/auth/first-login/first-login.component').then((m) => m.FirstLoginComponent), title: 'Première connexion · CARTATI' },

  // Cardholder space (role CLIENT, P6 Soufiane), C-01 … C-12
  {
    path: '',
    loadComponent: client,
    canActivate: [roleGuard('CLIENT')],
    children: [
      { path: 'accueil', loadComponent: () => import('./features/client/home/home.component').then((m) => m.HomeComponent), title: 'Accueil · CARTATI' },
      { path: 'cartes', loadComponent: () => import('./features/client/cards/cards.component').then((m) => m.CardsComponent), title: 'Mes cartes · CARTATI' },
      { path: 'cartes/virtuelle/nouvelle', loadComponent: () => import('./features/client/virtual-new/virtual-new.component').then((m) => m.VirtualNewComponent), title: 'Carte virtuelle · CARTATI' },
      { path: 'cartes/virtuelle/revelation', loadComponent: () => import('./features/client/virtual-reveal/virtual-reveal.component').then((m) => m.VirtualRevealComponent), title: 'Votre carte virtuelle · CARTATI' },
      { path: 'cartes/:id', loadComponent: () => import('./features/client/card-detail/card-detail.component').then((m) => m.CardDetailComponent), title: 'Carte · CARTATI' },
      { path: 'cartes/:id/donnees', loadComponent: () => import('./features/client/card-secrets/card-secrets.component').then((m) => m.CardSecretsComponent), title: 'Données de la carte · CARTATI' },
      { path: 'cartes/:id/plafonds', loadComponent: () => import('./features/client/limits/limits.component').then((m) => m.LimitsComponent), title: 'Plafonds · CARTATI' },
      { path: 'cartes/:id/recharger', loadComponent: () => import('./features/client/topup/topup.component').then((m) => m.TopupComponent), title: 'Recharger · CARTATI' },
      { path: 'operations', loadComponent: () => import('./features/client/operations/operations.component').then((m) => m.OperationsComponent), title: 'Opérations · CARTATI' },
      { path: 'operations/:id', loadComponent: () => import('./features/client/operation-detail/operation-detail.component').then((m) => m.OperationDetailComponent), title: 'Opération · CARTATI' },
      { path: 'securite/otp', loadComponent: () => import('./features/client/otp/otp.component').then((m) => m.OtpComponent), title: 'Confirmer un paiement · CARTATI' },
      { path: 'portefeuille', loadComponent: () => import('./features/client/wallet/wallet.component').then((m) => m.WalletComponent), title: 'Portefeuille · CARTATI' },
      { path: 'portefeuille/:id/qr', loadComponent: () => import('./features/client/wallet-qr/wallet-qr.component').then((m) => m.WalletQrComponent), title: 'Payer par QR · CARTATI' },
      { path: 'profil', loadComponent: () => import('./features/client/profile/profile.component').then((m) => m.ProfileComponent), title: 'Profil · CARTATI' }
    ]
  },

  // Agent back-office (G-01 … G-05); an ADMIN can open it too
  {
    path: 'agent',
    loadComponent: bank,
    canActivate: [roleGuard('AGENT', 'ADMIN')],
    children: [
      { path: '', loadComponent: () => import('./features/agent/agent-dashboard/agent-dashboard.component').then((m) => m.AgentDashboardComponent), title: 'Tableau de bord · CARTATI' },
      { path: 'clients', loadComponent: () => import('./features/agent/clients/clients.component').then((m) => m.ClientsComponent), title: 'Clients · CARTATI' },
      { path: 'clients/nouveau', loadComponent: () => import('./features/agent/new-client/new-client.component').then((m) => m.NewClientComponent), title: 'Nouveau client · CARTATI' },
      { path: 'clients/:id', loadComponent: () => import('./features/agent/client-file/client-file.component').then((m) => m.ClientFileComponent), title: 'Fiche client · CARTATI' }
    ]
  },

  // Admin back-office (D-01 … D-04)
  {
    path: 'admin',
    loadComponent: bank,
    canActivate: [roleGuard('ADMIN')],
    children: [
      { path: '', pathMatch: 'full', redirectTo: 'utilisateurs' },
      { path: 'utilisateurs', loadComponent: () => import('./features/admin/users/users.component').then((m) => m.UsersComponent), title: 'Utilisateurs · CARTATI' },
      { path: 'utilisateurs/nouveau', loadComponent: () => import('./features/admin/new-staff/new-staff.component').then((m) => m.NewStaffComponent), title: 'Créer un agent · CARTATI' },
      { path: 'utilisateurs/:id', loadComponent: () => import('./features/admin/user-file/user-file.component').then((m) => m.UserFileComponent), title: 'Fiche utilisateur · CARTATI' },
      { path: 'reconciliation', loadComponent: () => import('./features/admin/reconciliation/reconciliation.component').then((m) => m.ReconciliationComponent), title: 'Réconciliation · CARTATI' }
    ]
  },

  { path: '403', loadComponent: () => import('./features/auth/error-page/error-page.component').then((m) => m.ErrorPageComponent), data: { kind: '403' }, title: 'Accès refusé · CARTATI' },
  { path: '404', loadComponent: () => import('./features/auth/error-page/error-page.component').then((m) => m.ErrorPageComponent), data: { kind: '404' }, title: 'Page introuvable · CARTATI' },
  { path: '**', loadComponent: () => import('./features/auth/error-page/error-page.component').then((m) => m.ErrorPageComponent), data: { kind: '404' }, title: 'Page introuvable · CARTATI' }
];
