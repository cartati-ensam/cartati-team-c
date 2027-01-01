# Missing endpoints: cardholder-app

The cardholder app has three spaces: client (C-01 to C-12), agent (G-01 to G-05) and admin (D-01 to D-04). These screens need the endpoints below, and no backend exposes them yet.

How the frontend handles them today:

- **Mock mode** (`environment.useMocks = true`, the default): each one is simulated in `frontend/cardholder-app/src/app/data/**` with realistic data and every status.
- **HTTP mode**: the call throws `MissingEndpointError`. The screen shows "Endpoint manquant <id>". The code carries a `// TODO(MISSING-ENDPOINT: <id>)` marker.

Owners follow the current architecture (ADR-0004: 8 services):

- `card-service`: P6 Soufiane
- `issuer-service`: module `authorization` (P5 Btissam) and module `reconciliation` (P7 Mouad)
- `fraud-service`: module `token` (P4 Safia)
- `user-service`: P7 Mouad

All amounts are integer minor units (`amountMinor`, MAD cents). All errors are RFC 7807 `Problem` with a `code` from `contracts/common/common.yaml` (`ErrorCode`). One bank only (BIN 497010; prepaid cards 497011; virtual cards 497012).

**Status (2026-12-22): no endpoint is missing any more.** The last ones were implemented by their owners and are now wired in HTTP mode: ISS-02 (CFL-76), ISS-05 (CFL-156), ISS-06 (CFL-84), USR-02, USR-03 and USR-04 (CFL-154). The sections below are kept as the record of what each screen asked for.

Endpoints already wired (they exist today):

- `GET /api/issuer/accounts/{accountId}` (issuer-service, ISS-02: balance of each account)
- `GET /api/issuer/cards/{cardId}/usage` (issuer-service, ISS-05 / CFL-156: spent today / this month, shown with the limits; hidden while the issuer does not know a new card)
- `GET /api/issuer/otp/pending` (issuer-service, ISS-06 / CFL-84: 200 with the code, 204 when nothing is pending; the issuer only knows the merchant id)
- `GET /api/acquirer/merchants/{merchantId}/name` (acquirer-service, P2 Mohamed: the shop name shown in the history and next to the OTP code)
- `GET /api/users/stats`, `GET /api/users?q&role&status&page&size` (server-side filters), `PATCH /api/users/{id}/unblock`, `POST /api/users/{id}/reset-password` (user-service, USR-02/03/04 / CFL-154)

- `POST /api/auth/login`, `POST /api/auth/change-password`, `GET /api/users/me` (user-service)
- `GET /api/users?page&size`, `GET /api/users/{id}`, `POST /api/users`, `PATCH /api/users/{id}/block` (user-service, ADMIN only for block)
- `GET /api/cardholders/me` (card-service, CFL-76: the cardholder of `X-User-Id`; name and phone come from `GET /api/users/me`)
- `POST /api/cardholders` (with `firstName`, `lastName`, `phoneNumber` since CFL-155), `GET /api/cardholders/{holderId}`, `GET /api/cardholders/{holderId}/cards` (card-service)
- card-service access (CFL-155): a CLIENT reaches only their own cardholder, cards, limits and history; AGENT and ADMIN reach all of them. The roles come from the `X-User-Roles` header that the gateway must set from the JWT (requested from P7 Mouad); without it, everyone is treated as a CLIENT.
- `GET /api/cards/{cardId}`, `POST /api/cards/{cardId}/block`, `POST /api/cards/{cardId}/unblock`, `POST /api/cards/{cardId}/oppose` (card-service)
- `GET /api/cards/{cardId}/limits` (with `bounds` since CFL-155), `PUT /api/cards/{cardId}/limits` (card-service; outside the bounds: `400 VALIDATION_ERROR`)
- `GET /api/cardholders?q=&page=&size=` and `GET /api/cardholders/stats` (card-service, CFL-155: agent search and counters, AGENT or ADMIN; the status filter is applied on the page until USR-04)
- `GET /api/cardholders/{holderId}/operations`, `GET /api/operations/{operationId}?type=` (card-service, CFL-77: history fed by `card.operation.recorded`, owner only)
- `POST /api/cards` (card-service, CFL-120: `productType` CLASSIC or PREPAID, `kycLevel`, starting limits, no PAN/CVV for an AGENT or ADMIN; wired in G-03 and G-05 by CFL-127; see the CRD-04 section below)
- `POST /api/cards/virtual` (card-service, CFL-126; wired in C-08/C-09 by CFL-127; see the CRD-03 section below)
- `POST /api/issuer/accounts`, `POST /api/issuer/accounts/{accountId}/deposits` (issuer-service, CFL-75 and CFL-156; wired in G-03 and G-04 by CFL-127; see ISS-01 and ISS-04 below)
- `POST /api/issuer/prepaid/{cardId}/topup` (issuer-service, CFL-121; wired in C-10 by CFL-127; see ISS-03 below)
- `POST` / `DELETE /api/cards/{cardId}/wallet` (card-service, CFL-133; the QR code is built on the phone, no endpoint; see CRD-06 and TOK-01 below)
- `GET /api/reconciliation/reports/{date}` (issuer-service, module reconciliation, CFL-118: the discrepancies of one day, ADMIN only; wired in D-04)

---

### CRD-03 — POST /api/cards/virtual (done: backend CFL-126, app CFL-127)

- **Screens:** C-08 (new virtual card stepper), C-09 (one-time reveal of the PAN and CVV, 60 s)
- **Team / Service / Owner:** Team C / card-service / P6 Soufiane
- **Purpose:** The client creates a temporary virtual card from one of their cards (cahier §4): single use or valid a few hours, a maximum amount, optionally one merchant.
- **Headers:** `Idempotency-Key: <uuid>` (required: generated once when the form opens, sent again on every retry), `X-User-Id` (and `X-User-Roles`) set by the gateway.
- **Request:**
  ```json
  { "parentCardId": "…", "singleUse": true, "validityHours": 3, "maxAmountMinor": 150000, "merchantId": "MERCHANT-42" }
  ```
  - `validityHours`: 1 to 24. The card is closed automatically (`CLOSED`) once it is over.
  - `maxAmountMinor`: above 0, at most the parent card's daily limit.
  - `merchantId`: optional, the merchant id the switch sends (letters, digits, `-`, `_`, 64 max). Absent: usable everywhere.
  - The holder and the account come from the parent card.
- **Response:** `201` with the full PAN and CVV **once**:
  ```json
  { "card": { "id": "…", "holderId": "…", "productType": "VIRTUAL", "maskedPan": "497012******8841", "expiryMonth": 12, "expiryYear": 2026, "status": "ACTIVE", "accountId": "…", "createdAt": "…" },
    "rules": { "parentCardId": "…", "singleUse": true, "maxAmountMinor": 150000, "merchantId": "MERCHANT-42", "validUntil": "2026-12-19T04:00:00Z" },
    "pan": "4970121234568841", "cvv": "123" }
  ```
  Same `Idempotency-Key` and same request again: `200`, the same `card` and `rules`, **without** `pan` and `cvv` (show "carte déjà créée").
  Errors:
  - `400 VALIDATION_ERROR`: missing or invalid `Idempotency-Key`, validity outside 1–24 h, amount ≤ 0 or above the daily limit, bad `merchantId`, parent card is itself virtual
  - `401 UNAUTHENTICATED`: no `X-User-Id`
  - `403 FORBIDDEN`: not the holder of the parent card (AGENT and ADMIN may)
  - `404 CARD_NOT_FOUND`: unknown parent card
  - `409 CARD_NOT_ACTIVE`: parent card blocked, opposed, closed or expired
  - `409 IDEMPOTENCY_KEY_REUSED`: same key, different request
- **Notes:**
  - PAN on BIN 497012 with a valid Luhn digit, stored encrypted; the CVV only as `cvv_hmac`. Never logged.
  - The app keeps the PAN and CVV in memory only and wipes them after 60 s.
  - The rules are applied during a payment by CFL-128 (`VIRTUAL_*` results of the card check).

### CRD-04 — POST /api/cards with productType + limits (done: backend CFL-120, app CFL-127)

- **Screens:** G-03 (new client: issue the first card), G-05 (issue a card from the client file)
- **Team / Service / Owner:** Team C / card-service / P6 Soufiane
- **Purpose:** The agent picks the product (classic or prepaid), the identification level of a prepaid card and the starting limits.
- **Order for a prepaid card:** first create the PREPAID account at the issuer (`POST /api/issuer/accounts`, type `PREPAID`, P5 Btissam), then issue the card with that `accountId`.
- **Request:**
  ```json
  { "holderId": "…", "accountId": "…", "productType": "PREPAID", "kycLevel": "VERIFIED", "dailyLimitMinor": 500000, "monthlyLimitMinor": 2000000 }
  ```
  - `productType`: `CLASSIC` (default when absent) or `PREPAID`. `VIRTUAL` → `400` (use CRD-03).
  - `kycLevel`: `ANONYMOUS` or `VERIFIED`, required for `PREPAID`, refused for `CLASSIC`. Maximum balance: 2 000 MAD (anonymous), 20 000 MAD (verified), sent to issuer-service as `maxBalanceMinor` in `card.status.changed`.
  - `dailyLimitMinor`, `monthlyLimitMinor`: optional, within the bounds of `GET /api/cards/{cardId}/limits`; default limits otherwise.
- **Response:** `201` `{ "card": CardResponse }` with the **masked PAN only** when the caller is AGENT or ADMIN (`X-User-Roles`). Without a staff role the response also carries `pan` and `cvv` (unchanged).
  Errors:
  - `400 VALIDATION_ERROR`: limits outside the bounds, `kycLevel` missing or not allowed, `VIRTUAL` product
  - `400 LIMITS_INVALID`: daily limit above the monthly one
  - `404 CARDHOLDER_NOT_FOUND`: unknown holder (card-service cannot check the account: it lives in issuer-service)
- **Notes:**
  - PREPAID cards use BIN 497011 (routed by the switch, CFL-125).
  - The app (CFL-127) always sends `VERIFIED` for a prepaid card issued at the agency: the agent has checked the national ID (G-03 asks for it).

### CRD-06 — POST / DELETE /api/cards/{cardId}/wallet

- **Screens:** C-03 (add to wallet), C-11 (wallet)
- **Team / Service / Owner:** Team C / card-service / P6 Soufiane
- **Status:** done in CFL-133 (backend and app).
- **Purpose:** Add a card to the phone's wallet, or remove it. Only the card's holder (not an AGENT or ADMIN), only an `ACTIVE`, not expired, physical card.
- **Add:** `POST /api/cards/{cardId}/wallet` with `{ "deviceId": "<32 to 128 base64url characters>" }`.
  - The app makes `deviceId` = 32 random bytes in base64url and keeps it on the phone. It is the key of every QR cryptogram, so it is never shown, never put in the QR code, and card-service does not store it.
  - card-service decrypts the card number, calls fraud-service `POST /api/tokens` (P4 Safia, 1 s timeout) and keeps only the token in `wallet_provisions`.
  - `201 { "cardId": "…", "maskedPan": "497010******1234", "token": "…", "expiresAt": "…" }`, `Cache-Control: no-store`.
  - Adding the card again (new phone) revokes the previous token: one phone per card.
- **Remove:** `DELETE /api/cards/{cardId}/wallet` → `204`, also when the card was not in the wallet. The token is revoked at fraud-service.
- **Errors:**
  - `400 VALIDATION_ERROR`: virtual card, missing or too short `deviceId`
  - `401 UNAUTHENTICATED`: no `X-User-Id`
  - `403 FORBIDDEN`: not the card's holder (an AGENT or ADMIN too)
  - `404 CARD_NOT_FOUND`
  - `409 CARD_NOT_ACTIVE`: blocked, opposed, closed or expired card
  - `503 TOKEN_SERVICE_UNAVAILABLE`: fraud-service does not answer, or has no `TOKEN_ENCRYPTION_KEY`. Nothing is saved.
- **Notes:** An opposition revokes the token too (final). A blocked card keeps its token, but the card check (CFL-73) refuses its payments.

### ISS-01 — POST /api/issuer/accounts (done: backend CFL-75, app CFL-127)

- **Screens:** G-03 (new client: open the account), G-04 (open another account)
- **Team / Service / Owner:** Team C / issuer-service, module `authorization` / P5 Btissam
- **Purpose:** Open a bank account for a cardholder. Balances live in issuer-service, so the account is created there.
- **Request:** with an `Idempotency-Key` header (required, 64 characters at most; the app sends a UUID)
  ```json
  { "ownerUserId": "…", "type": "CHECKING|PREPAID", "currency": "MAD" }
  ```
  `ownerUserId` is the person (`users.id`, the same as `card_holders.user_id`), not the cardholder id.
- **Response:** `201 AccountResponse`:
  ```json
  { "id": "…", "type": "CHECKING", "status": "OPEN", "balanceMinor": 0, "holdMinor": 0, "availableMinor": 0, "currency": "MAD" }
  ```
  Errors:
  - `400 VALIDATION_ERROR`: unknown type, currency other than MAD, missing `Idempotency-Key`
- **Notes:**
  - AGENT and ADMIN only.
  - `type` uses the values of `accounts.account_type`. The response has the same shape as ISS-02.
  - Keep the owner of the account (see ISS-02, ownership check).

### ISS-02 — GET /api/issuer/accounts/{accountId} (proposed, CFL-76)

- **Screens:** C-01 (balance on the home screen), C-03, C-10 (prepaid top-up source), G-04 (client file)
- **Team / Service / Owner:** Team C / issuer-service, module `authorization` / P5 Btissam (her CFL-75)
- **Status:** **proposal from the app side (P6 Soufiane), to confirm by P5 Btissam.** The app is already wired to it
  (`HttpClientApi.accounts()`): until issuer-service exposes it, the call fails and the screen shows the error.
- **Purpose:** The balance and the available amount of one account. The `accounts` table of issuer_db has no
  `holder_id`, so the app does not ask "the accounts of a holder": it takes each card's `accountId` from card-service
  (`GET /api/cardholders/{id}/cards`) and asks the issuer for that account.
- **Request:** path `accountId` (UUID). No body. `X-User-Id` set by the gateway.
- **Response:** `200 AccountResponse`:
  ```json
  { "id": "…", "type": "CHECKING", "balanceMinor": 1000000, "holdMinor": 45000, "availableMinor": 955000, "currency": "MAD" }
  ```
  - `type`: `CHECKING` or `PREPAID` (the values of `accounts.account_type`)
  - `availableMinor` = `balance_cents − hold_cents` (money reserved by a payment not captured yet)

  Errors:
  - `401 UNAUTHENTICATED`: no `X-User-Id`
  - `403 FORBIDDEN`: the account is not the caller's
  - `404 NOT_FOUND`: unknown account
- **Notes:**
  - **Ownership check, to decide by P5 Btissam:** issuer-service does not know who owns an account. Either add the
    owner to `accounts` in a new migration (for example `user_id`, set when the account is created, see ISS-01), or ask
    card-service which holder uses this `accountId`.
  - **The account must exist** (ISS-01): today `POST /api/cards` (card-service) takes an `accountId` that nothing
    creates in issuer_db.
  - AGENT and ADMIN access (G-04) needs the role from the gateway (CFL-59 follow-up, P7 Mouad): not needed for CFL-76.

### ISS-03 — POST /api/issuer/prepaid/{cardId}/topup (done: backend CFL-121, app CFL-127)

- **Screens:** C-10 (top up a prepaid card)
- **Team / Service / Owner:** Team C / issuer-service, module `authorization` / P5 Btissam
- **Purpose:** Move money from the current account to the prepaid card, in one local transaction.
- **Request:**
  ```json
  { "sourceAccountId": "…", "amountMinor": 50000, "currency": "MAD" }
  ```
  With an `Idempotency-Key` header: a UUID, it becomes the `topupId`.
- **Response:** `200 { "topupId": "…", "cardId": "…", "amountMinor": 50000, "prepaidBalanceMinor": 120000, "sourceAvailableMinor": 830000, "createdAt": "…" }`
  Errors:
  - `400 VALIDATION_ERROR`: amount ≤ 0 or missing, currency other than MAD, no `Idempotency-Key`, card not prepaid, source not a current account
  - `401 UNAUTHENTICATED`: no `X-User-Id`
  - `403 FORBIDDEN`: the card or the source account is not the caller's
  - `404 NOT_FOUND`: unknown card or source account
  - `409 IDEMPOTENCY_CONFLICT`: same key with another top-up (card, source account, amount or currency)
  - `422 INSUFFICIENT_FUNDS`: not enough available money on the source account
  - `422 MAX_BALANCE_EXCEEDED`: prepaid balance above the `maxBalanceMinor` of the card, or `maxBalanceMinor` not known
  - `422 ACCOUNT_CLOSED`: source or prepaid account closed
- **Notes:**
  - Done in CFL-121 (contract `topUpPrepaid`). Both accounts locked, in one transaction: source − amount, prepaid + amount, one `topups` row, two ledger lines (`TOPUP_DEBIT` and `TOPUP`).
  - Emits `card.operation.recorded` (`TOPUP`, `CREDITEE`), so the card history (`GET /api/cardholders/{holderId}/operations`) shows a "Recharge".
  - **Needs `maxBalanceMinor` in `card.status.changed`** (card-service, P6, CFL-120): without it the limit of the identification level is unknown and the top-up is refused.

### ISS-04 — POST /api/issuer/accounts/{accountId}/deposits (done: backend CFL-156, app CFL-127)

- **Screens:** G-03 (first deposit), G-04 (deposit modal)
- **Team / Service / Owner:** Team C / issuer-service, module `authorization` / P5 Btissam
- **Purpose:** The agent records a cash deposit at the counter.
- **Request:**
  ```json
  { "amountMinor": 100000, "currency": "MAD", "label": "Dépôt espèces" }
  ```
  With an `Idempotency-Key` header. `label` is optional (100 characters at most).
- **Response:** `200 AccountResponse` with the new balance.
  Errors:
  - `400 VALIDATION_ERROR`: amount ≤ 0 or missing, currency other than MAD, no `Idempotency-Key` (400 as in common.yaml, not 422)
  - `401 UNAUTHENTICATED`: no `X-User-Id`
  - `404 NOT_FOUND`: unknown account
  - `409 IDEMPOTENCY_CONFLICT`: same key with another deposit (account, amount, currency or label)
  - `422 ACCOUNT_CLOSED`: closed account
  - `422 MAX_BALANCE_EXCEEDED`: prepaid account above the `maxBalanceMinor` of its card
- **Notes:**
  - Done in CFL-156. AGENT and ADMIN only: the gateway already keeps `POST /api/issuer/accounts/**` to them.
  - Under the account lock, in one transaction: balance + amount, one `deposits` row (`created_by` = the agent's `X-User-Id`), one `DEPOSIT` ledger line. The same key sent again credits nothing more.
  - No `card.operation.recorded`: a deposit is on an account, not a card. To add if the app must show it in the history.

### ISS-05 — amount spent today / this month per card

- **Screens:** C-03 (usage bars), C-04 (limits)
- **Team / Service / Owner:** Team C / issuer-service, module `authorization` / P5 Btissam
- **Purpose:** Show how much of the daily and monthly limit is used. The issuer already computes it to decide an authorization.
- **Request:** `GET /api/issuer/cards/{cardId}/usage`
- **Response:** `200 { "cardId": "…", "spentTodayMinor": 45000, "spentThisMonthMinor": 380000 }`
  Errors:
  - `401 UNAUTHENTICATED`: no `X-User-Id`
  - `403 FORBIDDEN`: the card is not on an account of the caller
  - `404 NOT_FOUND`: card unknown to the issuer
- **Notes:**
  - Done in CFL-156. Same figures as the limit check: approved payments, UTC days (today, and from the 1st of the month). A card that spent nothing gets 0 and 0.
  - A separate issuer endpoint, not merged into `GET /api/cards/{cardId}/limits`: card-service does not need to call issuer-service. The gateway already routes `/api/issuer/cards/**`.

### ISS-06 — GET /api/issuer/otp/pending

- **Screens:** C-07 (OTP screen of the simplified 3-D Secure)
- **Team / Service / Owner:** Team C / issuer-service, module `authorization` / P5 Btissam
- **Purpose:** In this project there is no SMS: the client reads the code of a pending challenge in the app, then types it on the merchant page.
- **Request:** no body; the holder comes from `X-User-Id`.
- **Response:** `200` with the newest code waiting, `204` when nothing is pending, `401` without `X-User-Id`. Both 200 and 204 carry `Cache-Control: no-store`:
  ```json
  { "transactionId": "…", "code": "482913", "amountMinor": 129900, "currency": "MAD", "merchantId": "M-001", "maskedPan": "497010******1234", "expiresAt": "2026-12-17T10:05:00Z" }
  ```
- **Notes:**
  - Done in CFL-84. `merchantId` instead of `merchantName`: the issuer only receives the merchant id from the switch.
  - The code is checked with its `OTP_HMAC_SECRET` HMAC, and kept AES-256-GCM encrypted (`OTP_ENCRYPTION_KEY`) only while the payment waits: wiped once it is decided or expired. Only the owner of the account gets it; it is never logged.

### TOK-01 — the wallet QR code (done in CFL-133: built on the phone, no endpoint)

- **Screens:** C-11b (wallet QR); read by A-06 in merchant-web (see PAY-02 in `cartati-team-a/MISSING-ENDPOINTS.md`)
- **Team / Service / Owner:** Team B / fraud-service, module `token` / P4 Safia
- **What changed:** no endpoint is needed. `POST /api/tokens` takes the card number in clear, so only card-service calls it (CRD-06), and the gateway does not route it. The phone builds each QR code itself.
- **QR text:** `CTI2.<token>.<nonce>.<cryptogram>`
  - `token`: the token from CRD-06 (43 base64url characters, no `.`)
  - `nonce`: a new UUID for every QR code
  - `cryptogram` = HMAC-SHA256(key = `deviceId`, message = `token + ":" + nonce`), lowercase hexadecimal (rule of fraud-service, `CryptogramVerifier`)
- **Payment:** the terminal (CFL-134, P2 Mohamed) splits the text on `.` and sends `token`, `nonce` and `cryptogram`, channel `WALLET_QR`. The switch asks fraud-service `/api/tokens/resolve` (contract fraud-service.provides-to.switch-service.yaml).
- **Notes:**
  - Single use: fraud-service refuses a nonce seen twice (CFL-132). The 60 s countdown of the app is only for the screen.
  - Never the card number in the QR code.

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
