# cardholder-app — CARTATI Banque (team C)

The bank's frontend: one Angular 17 + Ionic 8 project that runs in the browser and builds the mobile app with Capacitor.
It holds the three spaces of the issuing bank (one bank, BIN `497010`):

| Space | Role | Routes | Screens (design `SCREENS.md`) |
|---|---|---|---|
| Porteur (mobile-first) | `CLIENT` | `/accueil`, `/cartes`, `/cartes/:id`, `/cartes/:id/plafonds`, `/cartes/:id/recharger`, `/cartes/virtuelle/nouvelle`, `/cartes/virtuelle/revelation`, `/operations`, `/operations/:id`, `/securite/otp`, `/portefeuille`, `/portefeuille/:id/qr`, `/profil` | C-01 … C-12, C-11b |
| Agent (back-office) | `AGENT` (an `ADMIN` can open it too) | `/agent`, `/agent/clients`, `/agent/clients/nouveau`, `/agent/clients/:id` | G-01 … G-05 |
| Admin (back-office) | `ADMIN` | `/admin/utilisateurs`, `/admin/utilisateurs/nouveau`, `/admin/utilisateurs/:id` | D-01 … D-03 |
| Common | all | `/login`, `/premiere-connexion`, `/403`, `/404` + session-expired modal | S-01, S-01M, S-02 … S-05 |

Not part of the Maven build: CI runs `npm ci`, `npm run build` and `npm test` in `.github/workflows/frontend-cardholder-app.yml`.
The frontends are not in Docker (hosted on Vercel).

## Run

```bash
npm ci
npm start                 # http://localhost:4200, mock data
npm run build             # dist/cardholder-app/browser
npm run lint
npm test -- --watch=false --browsers=ChromeHeadless
```

### Demo accounts (mock mode)

Shown under the login form when `useMocks` is on.

| Phone | Password | Opens |
|---|---|---|
| 0612345678 | Salma2026ok | client Salma Alaoui (every card product and status) |
| 0623456701 | Agent2026ok | agent Youssef Benali |
| 0600112233 | Admin2026ok | admin Rachid Amrani |
| 0661229014 | Provisoire1 | client with a temporary password (S-02) |
| 0648217709 | anything | locked client (S-03) |

The pending 3-D Secure code (C-07) is `123456`, the same one the merchant-web demo terminal accepts.

## Mock or real backend

`src/environments/environment.ts`:

- `useMocks: true` (default): every screen works on an in-memory bank (`src/app/data/mock-bank.ts`), with network delays and all statuses and errors.
- `useMocks: false`: calls go through the gateway only (`gatewayBaseUrl`, `http://localhost:8080/api/...`), never straight to a service.

Each domain has an abstract API with a `Mock…` and an `Http…` implementation (`src/app/data/`), chosen in `data.providers.ts`; screens only inject the abstract class.
An endpoint the backend does not have yet throws `MissingEndpointError` in HTTP mode: the screen shows which one is missing.
See `MISSING-ENDPOINTS.md` at the root of the repo.

## Code map

```
src/app/
  core/         auth (session in sessionStorage, guards, interceptor), models, format (integer cents → "1 234,56 MAD")
  data/         AuthApi, ClientApi, AgentApi, AdminApi (Mock + Http), mock-bank
  shared/ui/    client shell (tab bar), bank shell (sidebar), card visual, operation row, toasts, QR
  features/     auth, client (porteur), agent, admin
src/styles/_cartati.scss   design system from the Claude Design export (do not edit by hand)
```

## Security rules followed by the UI

- The full card number and CVV are shown on one screen only (C-09, right after creating a virtual card), for 60 s, then wiped from memory; they are never stored, logged or put in a URL.
- The agent never sees a full card number (G-05 shows the masked PAN).
- Temporary passwords are shown once, right after creation or reset.
- The JWT lives in `sessionStorage` for the tab only; a 401 on an authenticated call opens the session-expired modal (S-04).
- Money is integer cents everywhere.
- `EN_ATTENTE` is never shown as a success.

## Mobile (Capacitor)

```bash
npm run build
npx cap add android     # once, creates android/ locally (not committed)
npx cap sync android
npx cap open android
```
