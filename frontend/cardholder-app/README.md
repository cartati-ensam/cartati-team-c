# cardholder-app — CARTATI Banque (team C)

The bank's frontend: one Angular 17 + Ionic 8 project that runs in the browser and builds the mobile app with Capacitor.
It holds the three spaces of the issuing bank (one bank, BIN `497010`):

| Space | Role | Routes | Screens (design `SCREENS.md`) |
|---|---|---|---|
| Porteur (mobile-first) | `CLIENT` | `/accueil`, `/cartes`, `/cartes/:id`, `/cartes/:id/plafonds`, `/cartes/:id/recharger`, `/cartes/virtuelle/nouvelle`, `/cartes/virtuelle/revelation`, `/operations`, `/operations/:id`, `/securite/otp`, `/portefeuille`, `/portefeuille/:id/qr`, `/profil` | C-01 … C-12, C-11b |
| Agent (back-office) | `AGENT` (an `ADMIN` can open it too) | `/agent`, `/agent/clients`, `/agent/clients/nouveau`, `/agent/clients/:id` | G-01 … G-05 |
| Admin (back-office) | `ADMIN` | `/admin/utilisateurs`, `/admin/utilisateurs/nouveau`, `/admin/utilisateurs/:id`, `/admin/reconciliation` | D-01 … D-04 |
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

## Mobile (Capacitor, CFL-80)

The Android app is the same Angular code, built with the `mobile` configuration:
`src/environments/environment.mobile.ts` replaces `environment.ts`. It always uses the real
backend (`useMocks: false`) and calls the gateway at `http://10.0.2.2:8080`, the address of
your PC as seen from the Android emulator. On a real phone on the same Wi-Fi, put your PC's IP
in that file (e.g. `http://192.168.1.20:8080`) and rebuild.

Needs: Node 20+, JDK 21, the Android SDK (Android Studio), `ANDROID_HOME` pointing to it.

```bash
npx cap add android            # once: creates android/ locally (ignored by git)
npm run android:sync           # mobile build + copy into android/
cd android && ./gradlew assembleDebug   # Windows: gradlew.bat assembleDebug
# APK: android/app/build/outputs/apk/debug/app-debug.apk
npx cap open android           # or open it in Android Studio and press Run on an emulator
```

To try it, start the whole system first (`cartati-platform/deploy`, `docker compose --env-file .env up -d`),
then log in on the phone and open the home screen: the balance comes from issuer-service.

CI builds the same debug APK on every PR that touches the app: Actions > the run >
Artifacts > `cartati-banque-debug-apk`.

The app is served from `http://localhost` inside the WebView and talks to the gateway over plain
HTTP (`server.androidScheme` and `server.cleartext` in `capacitor.config.ts`), because the demo
gateway has no TLS. A real deployment puts the gateway behind HTTPS and removes both settings.
