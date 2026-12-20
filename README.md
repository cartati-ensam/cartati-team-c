# cartati-team-c — Équipe C — Banque émettrice

Part of **CARTATI**. Jira component: `Equipe-C` (project key `CFL`).
Shared contracts, starter services and deployment live in
[`cartati-platform`](https://github.com/cartati-ensam/cartati-platform).

```
cartati-team-c/
├── backend/                  Maven build (parent pom + wrapper): the Spring Boot services
│   ├── issuer-service/       modules: authorization, reconciliation
│   └── card-service/
├── frontend/
│   └── cardholder-app/       Ionic + Angular (+ Capacitor for mobile), hosted on Vercel
├── stubs/                    sample clearing files for the reconciliation module
└── .github/workflows/        backend.yml (all services), frontend-cardholder-app.yml
```

## Services

| Service | Port | Database | Modules (owner) |
|---|---|---|---|
| `issuer-service` | 8087 | `issuer_db` | **authorization** (P5 Btissam): decision, accounts and balances, holds, ledger, daily spend, OTP, reversals, refunds, prepaid top-ups. Balance check + debit in one local transaction. Checks status, CVV and expiry with card-service during each authorization.<br>**reconciliation** (P7 Mouad): receives the clearing file every evening, debits the captured payments and records the differences with the issuer's own operations. |
| `card-service` | 8090 | `card_db` | Cardholders, cards (Luhn, CVV, expiry), limits, block/opposition, virtual and prepaid cards, wallet provisioning. The only place, with the token vault, that stores the encrypted PAN. Publishes `card.status.changed`. Owner: P6 Soufiane. Kept apart from issuer-service on purpose: it isolates the card numbers. |

### Modules inside a service (ADR-0004)

issuer-service is one Spring Boot app split into modules, one top-level package each, with the
usual layers inside:

```
com.cartati.issuer
├── IssuerServiceApplication
├── shared/                   what every module needs (clock)
├── authorization/            domain/ dto/ repository/ service/ web/ client/ config/ exception/ messaging/
└── reconciliation/           same layers
```

- A module calls another one **only through its `service` package**, never its repositories,
  entities or controllers. `ModuleBoundariesTest` (ArchUnit) fails the build otherwise.
- Inside the app, modules call each other in Java (one local transaction). RabbitMQ is only
  for talking to **other** services.
- One database, each module owns its tables. One Flyway folder per module:
  `db/migration/authorization` (V1 to V99) and `db/migration/reconciliation` (V100 and up).

## Frontend

| Folder | What |
|---|---|
| `frontend/cardholder-app` | ONE Ionic + Angular project: runs in the browser as the web app (hosted on Vercel), Capacitor builds the mobile app from the same code. Balance, operations, blocking, limits, virtual cards, wallet, plus an agent area. Not in Docker. |

## Run locally

Prerequisites: Java 21, Docker. Maven is not needed: use the wrapper in `backend/`.

```bash
# 1. Shared infra (postgres with one DB per service, rabbitmq, zipkin), from cartati-platform:
docker compose -f ../cartati-platform/deploy/docker-compose.infra.yml --env-file ../cartati-platform/deploy/.env up -d

# 2. Discovery + gateway + user-service (cartati-platform), or run them from the IDE

# 3. A service
cd backend
./mvnw -pl issuer-service spring-boot:run      # or card-service

# All builds and tests (what CI runs; tests start PostgreSQL with Testcontainers)
./mvnw verify
```

Swagger UI: `http://localhost:<port>/swagger-ui.html` · Health: `/actuator/health`

## CI/CD

`.github/workflows/backend.yml`: one job per service (matrix). Build and tests on every PR; on
`main`, CI builds the jar, then the image `ghcr.io/cartati-ensam/<service>:<sha>` (and `latest`).
The Dockerfiles only copy the jar: no Maven and no secret inside Docker.

## Contracts

Clients/servers are generated from `cartati-platform/contracts` at the tag set in
`backend/pom.xml` → `contracts.version`. Moving to a new version is a PR linked to a Jira ticket.

## Conventions

See `cartati-platform/docs/conventions.md` — branches `feature/CFL-42-short-name`,
commits `CFL-42 add automatic reversal`, PR title starts with the Jira key.
