# cardholder-app

ONE Ionic + Angular project: runs in the browser as the web app, Capacitor builds the mobile app from the same code. Balance, operations, blocking, limits, virtual cards, wallet.

Not part of the Maven build — built by npm in `.github/workflows/frontend-cardholder-app.yml`.

## Generate the project (once, from `frontend/`)

```bash
cd frontend
rm cardholder-app/README.md
npx @ionic/cli start cardholder-app tabs --type=angular --capacitor --no-git
```

Then calls go through the gateway only (`http://localhost:8080/api/...`), never directly to a service.
