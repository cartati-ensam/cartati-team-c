# cartati-team-c — Équipe C — Banque émettrice

Part of **CARTATI**. Jira component: `Equipe-C` (project key `CFL`).
Shared contracts, starter services and deployment live in
[`cartati-platform`](https://github.com/cartati-ensam/cartati-platform).

## Services

| Service | Port | Database | Responsibility |
|---|---|---|---|
| `issuer-auth-service` | 8087 | `issuer_db` | Authorization decision: accounts and balances, holds, ledger, daily spend, OTP, reversals, refunds, prepaid top-ups. Balance check + debit in one local transaction (`version` or `SELECT … FOR UPDATE`). Checks card status, CVV and expiry with card-service during the authorization. Owner: P5. |
| `card-service` | 8090 | `card_db` | Cardholders, cards (Luhn, CVV, expiry), limits, block/opposition, virtual and prepaid cards, wallet provisioning. The only place, with token_db, that stores the encrypted PAN. Publishes `card.status.changed`. Owner: P6. |
| `reconciliation-service` | 8088 | `recon_db` | Receives the clearing file, runs the reconciliation batch, records discrepancies. Reads issuer data through its API, never its database. Owner: P7. |

## Frontend

| Folder | What |
|---|---|
| `frontend/cardholder-app` | ONE Ionic + Angular project: runs in the browser as the web app, Capacitor builds the mobile app from the same code. Balance, operations, blocking, limits, virtual cards, wallet. |

## Run locally

Prerequisites: Java 21, Maven 3.9, Docker.

```bash
# 1. Shared infra (postgres with one DB per service, rabbitmq, zipkin, prometheus, grafana)
#    from the cartati-platform repo:
docker compose -f ../cartati-platform/deploy/docker-compose.infra.yml --env-file ../cartati-platform/deploy/.env up -d

# 2. Discovery + gateway + user-service (cartati-platform), or run them from the IDE

# 3. Stubs of the other teams (if they are not running)
docker compose -f stubs/docker-compose.stubs.yml up -d

# 4. A service
mvn -pl services/<service> spring-boot:run
```

Swagger UI: `http://localhost:<port>/swagger-ui.html` · Health: `/actuator/health`

## Contracts

Clients/servers are generated from `cartati-platform/contracts` at the tag set in
`pom.xml` → `contracts.version`. Moving to a new version is a PR linked to a Jira ticket.

## Conventions

See `cartati-platform/docs/conventions.md` — branches `feature/CFL-42-short-name`,
commits `CFL-42 add automatic reversal`, PR title starts with the Jira key.
