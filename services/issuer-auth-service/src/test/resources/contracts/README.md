# Contracts used by the contract test (CFL-74)

Exact copies, NOT to edit here:

| File | Copied from |
|---|---|
| `switch-issuer.yaml` | `cartati-platform/contracts/switch-issuer.yaml` |
| `common/common.yaml` | `cartati-platform/contracts/common/common.yaml` |

Source: `cartati-platform` branch `main`, commit `31f57f5` (2026-12-14), contracts still **DRAFT v0.1.0**.

Why a copy: no contract tag exists yet (`contracts-v1.0` is not published), so the test cannot
download a fixed version. When `contracts-v1.0` is tagged, replace these two files with the
tagged version (or point `AuthorizationContractTest` to `${contracts.base-url}`), in a PR linked
to a Jira ticket, and run the test again.
