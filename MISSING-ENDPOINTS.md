# Missing endpoints: cardholder-app

The cardholder app has three spaces: client (C-01 to C-12), agent (G-01 to G-05) and admin (D-01 to D-03). These screens need the endpoints below, and no backend exposes them yet.

How the frontend handles them today:

- **Mock mode** (`environment.useMocks = true`, the default): each one is simulated in `frontend/cardholder-app/src/app/data/**` with realistic data and every status.
- **HTTP mode**: the call throws `MissingEndpointError`. The screen shows "Endpoint manquant <id>". The code carries a `// TODO(MISSING-ENDPOINT: <id>)` marker.

Owners follow the current architecture (ADR-0004: 8 services):

- `card-service`: P6 Soufiane
- `issuer-service`: module `authorization` (P5 Btissam) and module `reconciliation` (P7 Mouad)
- `fraud-service`: module `token` (P4 Safia)
- `user-service`: P7 Mouad

All amounts are integer minor units (`amountMinor`, MAD cents). All errors are RFC 7807 `Problem` with a `code` from `contracts/common/common.yaml` (`ErrorCode`). One bank only (BIN 497010).

| id | endpoint | team | service | owner | screens |
|---|---|---|---|---|---|
| CRD-01 | `GET /api/cardholders/me` | C | card-service | P6 Soufiane | C-01 to C-12 |
| CRD-02 | `GET /api/cardholders/{holderId}/operations` + `GET /api/operations/{operationId}` | C | card-service | P6 Soufiane | C-01, C-03, C-05, C-06 |
| CRD-03 | `POST /api/cards/virtual` | C | card-service | P6 Soufiane | C-08, C-09 |
| CRD-04 | `POST /api/cards` with `productType` + limits, no PAN/CVV for an agent | C | card-service | P6 Soufiane | G-03, G-05 |
| CRD-05 | limit bounds in `GET /api/cards/{cardId}/limits` | C | card-service | P6 Soufiane | C-04 |
| CRD-06 | `POST` / `DELETE /api/cards/{cardId}/wallet` | C | card-service | P6 Soufiane | C-03, C-11 |
| CRD-07 | `GET /api/cardholders?q=&status=&page=&size=` + `GET /api/cardholders/stats` | C | card-service | P6 Soufiane | G-01, G-02 |
| ISS-01 | `POST /api/issuer/accounts` | C | issuer-service · authorization | P5 Btissam | G-03, G-04 |
| ISS-02 | `GET /api/issuer/accounts?holderId=` | C | issuer-service · authorization | P5 Btissam | C-01, C-10, G-04 |
| ISS-03 | `POST /api/issuer/prepaid/{cardId}/topup` | C | issuer-service · authorization | P5 Btissam | C-10 |
| ISS-04 | `POST /api/issuer/accounts/{accountId}/deposits` | C | issuer-service · authorization | P5 Btissam | G-03, G-04 |
| ISS-05 | amount spent today / this month per card | C | issuer-service · authorization | P5 Btissam | C-03, C-04 |
| ISS-06 | `GET /api/issuer/otp/pending` | C | issuer-service · authorization | P5 Btissam | C-07 |
| TOK-01 | `POST /api/tokens` (one-time wallet QR token) | B | fraud-service · token | P4 Safia | C-11b (read by A-06 in merchant-web) |
| USR-02 | `PATCH /api/users/{id}/unblock` (+ unlock after 5 failures) | platform | user-service | P7 Mouad | D-03, G-04 |
| USR-03 | `POST /api/users/{id}/reset-password` | platform | user-service | P7 Mouad | D-03 |
| USR-04 | server filters on `GET /api/users`, more fields in `UserResponse`, `GET /api/users/stats` | platform | user-service | P7 Mouad | D-01, D-03 |

Endpoints already wired (they exist today):

- `POST /api/auth/login`, `POST /api/auth/change-password`, `GET /api/users/me` (user-service)
- `GET /api/users?page&size`, `GET /api/users/{id}`, `POST /api/users`, `PATCH /api/users/{id}/block` (user-service, ADMIN only for block)
- `POST /api/cardholders`, `GET /api/cardholders/{holderId}`, `GET /api/cardholders/{holderId}/cards` (card-service)
- `GET /api/cards/{cardId}`, `POST /api/cards/{cardId}/block`, `POST /api/cards/{cardId}/unblock`, `POST /api/cards/{cardId}/oppose` (card-service)
- `GET /api/cards/{cardId}/limits`, `PUT /api/cards/{cardId}/limits` (card-service)
- `POST /api/cards` (card-service, today only `{holderId, accountId}`: see CRD-04)

---

### CRD-01 — GET /api/cardholders/me

- **Screens:** C-01 to C-12 (every client screen starts from the holder of the logged-in user)
- **Team / Service / Owner:** Team C / card-service / P6 Soufiane
- **Purpose:** Find the cardholder linked to the logged-in user. Today the app only knows the `userId` from the JWT, and card-service only exposes `GET /api/cardholders/{holderId}`.
- **Request:** no body. The gateway sets `X-User-Id` from the token; the service looks up `cardholders.user_id`.
- **Response:** `200 CardholderResponse`:
  ```json
  { "id": "…", "userId": "…", "firstName": "Salma", "lastName": "Bennani", "phone": "0612345678", "status": "ACTIVE", "createdAt": "2026-12-01T09:00:00Z" }
  ```
  Errors:
  - `404 NOT_FOUND`: no cardholder for this user (for example a staff account)
- **Notes:** Never trust a `holderId` sent by the client: the other client endpoints must check that the card or holder belongs to `X-User-Id` (ownership check, P6 Soufiane).

### CRD-02 — GET /api/cardholders/{holderId}/operations + GET /api/operations/{operationId}

- **Screens:** C-01 (last operations), C-03 (card detail), C-05 (history with filters and infinite scroll), C-06 (operation detail)
- **Team / Service / Owner:** Team C / card-service / P6 Soufiane
- **Purpose:** The card history. It is fed by the `card.operation.recorded` event (issuer-service → card-service, carries `cardId`), because only the issuer knows which card paid.
- **Request:** `GET /api/cardholders/{holderId}/operations?cardId=&type=PAYMENT|REFUND|TOPUP|DEPOSIT&month=YYYY-MM&page=0&size=20`. `GET /api/operations/{operationId}` for one line.
- **Response:** `200 Page<OperationResponse>`:
  ```json
  { "content": [ { "id": "…", "transactionId": "…", "cardId": "…", "maskedPan": "497010******1234", "type": "PAYMENT", "status": "CAPTUREE", "amountMinor": 45000, "currency": "MAD", "merchantName": "Marjane Ain Sebaa", "occurredAt": "2026-12-16T18:42:00Z" } ],
    "page": 0, "size": 20, "totalElements": 57, "totalPages": 3 }
  ```
  Errors:
  - `404 NOT_FOUND`: unknown holder or operation
  - `403 FORBIDDEN`: not the logged-in holder
- **Notes:**
  - Statuses are the transaction statuses of the contracts (`EN_ATTENTE`, `OTP_REQUIRED`, `AUTORISEE`, `REFUSEE`, `ANNULEE`, `CAPTUREE`, `REMBOURSEE`).
  - `UNIQUE (transaction_id, type)` on the history table so a replayed event is not counted twice.

### CRD-03 — POST /api/cards/virtual

- **Screens:** C-08 (new virtual card stepper), C-09 (one-time reveal of the PAN and CVV, 60 s)
- **Team / Service / Owner:** Team C / card-service / P6 Soufiane
- **Purpose:** The client creates a virtual card for online payments, with a validity, a maximum amount and optionally one merchant.
- **Request:**
  ```json
  { "holderId": "…", "accountId": "…", "validity": "ONE_SHOT|DAYS_30|MONTHS_12", "maxAmountMinor": 200000, "merchantName": "Jumia" }
  ```
- **Response:** `201` with the full PAN and CVV **once**, then never again:
  ```json
  { "card": { "id": "…", "productType": "VIRTUAL", "maskedPan": "497010******8841", "expiry": "2027-01", "status": "ACTIVE" }, "pan": "4970101234568841", "cvv": "123" }
  ```
  Errors:
  - `422 VALIDATION_ERROR`: amount ≤ 0 or above the account limits
  - `403 FORBIDDEN`: not the logged-in holder
- **Notes:**
  - PAN with BIN 497010 and a valid Luhn digit. The PAN is stored encrypted, the CVV only as `cvv_hmac`.
  - Never log the PAN or the CVV. The app keeps them in memory only and wipes them after 60 s.
  - Must use an idempotency key (`Idempotency-Key` header) so a double tap does not create two cards.

### CRD-04 — POST /api/cards with productType + limits

- **Screens:** G-03 (new client: issue the first card), G-05 (issue a card from the client file)
- **Team / Service / Owner:** Team C / card-service / P6 Soufiane
- **Purpose:** The agent picks the product (classic or prepaid) and the starting limits. Today the endpoint only takes `{holderId, accountId}`.
- **Request:**
  ```json
  { "holderId": "…", "accountId": "…", "productType": "CLASSIC|PREPAID", "dailyLimitMinor": 500000, "monthlyLimitMinor": 2000000 }
  ```
- **Response:** `201 CardResponse` with the **masked PAN only**:
  ```json
  { "id": "…", "productType": "CLASSIC", "maskedPan": "497010******1234", "expiry": "2029-12", "status": "ACTIVE" }
  ```
  Errors:
  - `422 VALIDATION_ERROR`: limits outside the bounds (see CRD-05)
  - `404 NOT_FOUND`: unknown holder or account
- **Notes:** **Security:** today `POST /api/cards` returns the full PAN and the CVV to the agent. An agent must never see them. Return the masked PAN only (the CVV is sent to the client by another channel, or not at all in this project).

### CRD-05 — limit bounds in GET /api/cards/{cardId}/limits

- **Screens:** C-04 (limits sliders)
- **Team / Service / Owner:** Team C / card-service / P6 Soufiane
- **Purpose:** The sliders need the minimum and maximum allowed. They are in card-service `application.yml` (max 50 000 MAD/day and 200 000 MAD/month) but not in the response.
- **Request:** unchanged.
- **Response:** add to `CardLimitsResponse`:
  ```json
  { "dailyLimitMinor": 500000, "monthlyLimitMinor": 2000000, "bounds": { "dailyMinMinor": 10000, "dailyMaxMinor": 5000000, "monthlyMinMinor": 10000, "monthlyMaxMinor": 20000000 } }
  ```
- **Notes:** Today the app uses these values hard-coded (`DEFAULT_BOUNDS`). The backend has no minimum; the app uses 100 MAD. `PUT` must still reject values outside the bounds with `422 VALIDATION_ERROR`.

### CRD-06 — POST / DELETE /api/cards/{cardId}/wallet

- **Screens:** C-03 (add to wallet), C-11 (wallet)
- **Team / Service / Owner:** Team C / card-service / P6 Soufiane
- **Purpose:** Add a card to the in-app wallet, or remove it. Only an `ACTIVE` card can be added.
- **Request:** no body.
- **Response:** `200 CardResponse` with `"inWallet": true|false`.
  Errors:
  - `409 INVALID_STATUS_TRANSITION`: card not active
  - `403 FORBIDDEN`: not the logged-in holder
- **Notes:** Idempotent: adding a card already in the wallet returns the same 200. Removing it also invalidates its QR tokens (TOK-01).

### CRD-07 — GET /api/cardholders (search, recent) + GET /api/cardholders/stats

- **Screens:** G-01 (agent dashboard: counters, recent clients, live search), G-02 (client list)
- **Team / Service / Owner:** Team C / card-service / P6 Soufiane
- **Purpose:** The agent searches a client by name, phone or last 4 digits of a card.
- **Request:** `GET /api/cardholders?q=&status=ACTIVE|BLOCKED&page=0&size=20&sort=createdAt,desc`. `GET /api/cardholders/stats`.
- **Response:**
  - list: `200 Page<CardholderRow>`, each row with `id, firstName, lastName, phone, status, cardsCount, maskedPans[], lastAction, createdAt`
  - stats: `200 { "clients": 128, "createdThisMonth": 14, "cardsIssuedThisMonth": 21, "opposedCards": 3 }`
- **Notes:** AGENT and ADMIN only. Search on the last 4 digits uses the stored masked PAN, never the full PAN.

### ISS-01 — POST /api/issuer/accounts

- **Screens:** G-03 (new client: open the account), G-04 (open another account)
- **Team / Service / Owner:** Team C / issuer-service, module `authorization` / P5 Btissam
- **Purpose:** Open a bank account for a cardholder. Balances live in issuer-service, so the account is created there.
- **Request:**
  ```json
  { "holderId": "…", "type": "CURRENT|PREPAID" }
  ```
- **Response:** `201 AccountResponse`:
  ```json
  { "id": "…", "holderId": "…", "type": "CURRENT", "rib": "…", "balanceMinor": 0, "availableMinor": 0, "currency": "MAD", "status": "ACTIVE" }
  ```
  Errors:
  - `422 VALIDATION_ERROR`: unknown type
- **Notes:** AGENT and ADMIN only.

### ISS-02 — GET /api/issuer/accounts?holderId=

- **Screens:** C-01 (balance on the home screen), C-10 (prepaid top-up source), G-04 (client file)
- **Team / Service / Owner:** Team C / issuer-service, module `authorization` / P5 Btissam
- **Purpose:** The accounts of a holder with their balance and available amount (balance minus holds).
- **Request:** query `holderId`.
- **Response:** `200 AccountResponse[]` (same shape as ISS-01).
- **Notes:** A CLIENT may only read their own holder (ownership check); AGENT and ADMIN can read any.

### ISS-03 — POST /api/issuer/prepaid/{cardId}/topup

- **Screens:** C-10 (top up a prepaid card)
- **Team / Service / Owner:** Team C / issuer-service, module `authorization` / P5 Btissam
- **Purpose:** Move money from the current account to the prepaid card, in one local transaction.
- **Request:**
  ```json
  { "sourceAccountId": "…", "amountMinor": 50000 }
  ```
  With an `Idempotency-Key` header.
- **Response:** `200 { "operationId": "…", "prepaidBalanceMinor": 120000, "sourceAvailableMinor": 830000 }`
  Errors:
  - `422 VALIDATION_ERROR` with detail "insufficient funds": not enough on the source account (no such `ErrorCode` today)
  - `422 VALIDATION_ERROR`: amount ≤ 0 or above the max prepaid balance
- **Notes:** Must emit `card.operation.recorded` so the history (CRD-02) shows a "Recharge".

### ISS-04 — POST /api/issuer/accounts/{accountId}/deposits

- **Screens:** G-03 (first deposit), G-04 (deposit modal)
- **Team / Service / Owner:** Team C / issuer-service, module `authorization` / P5 Btissam
- **Purpose:** The agent records a cash deposit at the counter.
- **Request:**
  ```json
  { "amountMinor": 100000, "label": "Dépôt espèces" }
  ```
  With an `Idempotency-Key` header.
- **Response:** `200 AccountResponse` with the new balance.
  Errors:
  - `422 VALIDATION_ERROR`: amount ≤ 0
  - `404 NOT_FOUND`: unknown account
- **Notes:** AGENT and ADMIN only. Keep who made the deposit (`created_by`).

### ISS-05 — amount spent today / this month per card

- **Screens:** C-03 (usage bars), C-04 (limits)
- **Team / Service / Owner:** Team C / issuer-service, module `authorization` / P5 Btissam
- **Purpose:** Show how much of the daily and monthly limit is used. The issuer already computes it to decide an authorization.
- **Request:** `GET /api/issuer/cards/{cardId}/usage`
- **Response:** `200 { "spentTodayMinor": 45000, "spentThisMonthMinor": 380000 }`
- **Notes:** Could also be merged into the CRD-05 response, but card-service would then call issuer-service. A separate issuer endpoint is simpler.

### ISS-06 — GET /api/issuer/otp/pending

- **Screens:** C-07 (OTP screen of the simplified 3-D Secure)
- **Team / Service / Owner:** Team C / issuer-service, module `authorization` / P5 Btissam
- **Purpose:** In this project there is no SMS: the client reads the code of a pending challenge in the app, then types it on the merchant page.
- **Request:** no body; the holder comes from `X-User-Id`.
- **Response:** `200` or `204` when nothing is pending:
  ```json
  { "transactionId": "…", "code": "482913", "merchantName": "Jumia", "amountMinor": 129900, "currency": "MAD", "maskedPan": "497010******1234", "expiresAt": "2026-12-17T10:05:00Z" }
  ```
- **Notes:**
  - The OTP is stored as `OTP_HMAC_SECRET` HMAC; this endpoint must return the clear code only to its owner and never log it.
  - Needs an agreement between P5 Btissam and P6 Soufiane on where the clear code is kept (short TTL, wiped after use).

### TOK-01 — POST /api/tokens

- **Screens:** C-11b (wallet QR); read by A-06 in merchant-web (see PAY-02 in `cartati-team-a/MISSING-ENDPOINTS.md`)
- **Team / Service / Owner:** Team B / fraud-service, module `token` / P4 Safia
- **Purpose:** Get a one-time token and cryptogram for a card in the wallet. The app turns it into a QR the terminal scans.
- **Request:**
  ```json
  { "cardId": "…", "channel": "WALLET_QR" }
  ```
- **Response:** `201 { "token": "tok_…", "cryptogram": "cry_…", "expiresAt": "…" }`. The app encodes `CTI1.<token>.<cryptogram>`, valid 60 s; it asks a new one on expiry.
  Errors:
  - `409 INVALID_STATUS_TRANSITION`: card not active or not in the wallet
- **Notes:** Single use: a token already used or expired is refused at authorization. Never put the PAN in the QR.

### USR-02 — PATCH /api/users/{id}/unblock

- **Screens:** D-03 (unblock or unlock a user), G-04 (agent blocks or unblocks a client's access)
- **Team / Service / Owner:** platform / user-service / P7 Mouad
- **Purpose:** Undo `PATCH /api/users/{id}/block`, and unlock an account locked after 5 failed logins (resets `failed_attempts` and `locked_at`).
- **Request:** no body.
- **Response:** `200 UserResponse` with `status: ACTIVE`.
  Errors:
  - `404 NOT_FOUND`
  - `403 FORBIDDEN`: role not allowed
- **Notes:**
  - Today block is ADMIN only, so an AGENT gets 403 on G-04. Decide whether an AGENT may block and unblock a CLIENT (never staff).
  - An admin must not block themselves (the mock answers `409`).

### USR-03 — POST /api/users/{id}/reset-password

- **Screens:** D-03
- **Team / Service / Owner:** platform / user-service / P7 Mouad
- **Purpose:** The admin generates a new temporary password; the user must change it at the next login (first-login flow).
- **Request:** no body.
- **Response:** `200 { "temporaryPassword": "…" }`, shown once to the admin.
- **Notes:** ADMIN only. Never log the password. The temporary password must follow the same rule (10+ characters, lowercase, uppercase, digit).

### USR-04 — filters, fields and stats on /api/users

- **Screens:** D-01 (user list with counters and filters), D-03 (user file)
- **Team / Service / Owner:** platform / user-service / P7 Mouad
- **Purpose:** The admin list filters by text, role and status; today `GET /api/users` only pages, so the app filters the current page client-side.
- **Request:** `GET /api/users?q=&role=CLIENT|AGENT|ADMIN&status=ACTIVE|BLOCKED|LOCKED&page=&size=`, `GET /api/users/stats`.
- **Response:**
  - `UserResponse` gets `lastLoginAt`, `failedAttempts`, `lockedAt`, `createdBy`
  - stats: `200 { "clients": 128, "agents": 6, "admins": 2, "locked": 1 }`
- **Notes:** `LOCKED` is not a `UserStatus`: it means `BLOCKED` with `lockedAt` set (the 5-failures ticket).

---

## Other things to agree on (not endpoints)

- **Gateway routes + CORS (CFL-60, P7 Mouad):** the app calls everything through the gateway (8080): `/api/auth/**`, `/api/users/**` → user-service; `/api/cardholders/**`, `/api/cards/**`, `/api/operations/**` → card-service; `/api/issuer/**` → issuer-service; `/api/tokens/**` → fraud-service. CORS must allow the Vercel origin and `capacitor://localhost` / `http://localhost` for the mobile build.
- **Ownership checks (P6 Soufiane, P5 Btissam):** every client endpoint must check that the card, account or holder belongs to `X-User-Id`.
- **Temporary password timing (G-03):** the design shows it at step 1, but `POST /api/users` generates it, so the app shows it once **after** creation.
- **Password rule:** the backend rule wins over the design: 10+ characters with a lowercase letter, an uppercase letter and a digit.
- **Locked login:** the app shows S-03 on `403 ACCOUNT_BLOCKED`.
