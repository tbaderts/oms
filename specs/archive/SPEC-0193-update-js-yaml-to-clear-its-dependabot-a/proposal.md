# Proposal — SPEC-0193: Update js-yaml to clear its Dependabot alerts

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

On 2026-12-30 at 21:02 UTC an advisory was published for `js-yaml` (GHSA-2xrw-5p2q-h55j, high): a crafted
YAML file of about 1 MB can use so much memory that the process crashes. It affects availability only.
Versions 4.0.0 to 4.3.2 are affected; 4.3.3 has the fix.

Dependabot opened two alerts, both for the installed version 4.3.2:

| Where | Comes from | Used for |
|---|---|---|
| `oms-ui/frontend` | ESLint (`@eslint/eslintrc`) | Lint, development only |
| `tools/okf-check` | direct dependency | Reads the front matter of the knowledge base pages, on the maintainer's machine and in CI |

The practical risk is low, because both normally read only files of this repository. While the alerts are
open, a more important one is easier to miss.

## What Changes

- Both places use a `js-yaml` version without this vulnerability.
- Nothing changes for users of the OMS or for the result of the checks.

## Scope

### In scope

- The `js-yaml` version that `oms-ui/frontend` and `tools/okf-check` install.

### Out of scope

- `tools/docs-check`: it has 4.3.3 already.
- `js-yaml` 5, a new major version.
- The alerts that Dependabot dismissed by its own rule (`parse5`, `semver`, `ws`), and all other updates.
- The sibling repositories developer-cockpit and knowledge-server.

## Acceptance Criteria

- **AC-1** — Given a clean install from the lock file of `oms-ui/frontend`, when `npm ls js-yaml --all` runs,
  then every listed `js-yaml` is 4.3.3 or a later 4.x version.
- **AC-2** — Given a clean install from the lock file of `tools/okf-check`, when `npm ls js-yaml --all` runs, then
  every listed `js-yaml` is 4.3.3 or a later 4.x version.
- **AC-3** — Given the updated lock files, when they are compared with the previous ones, then `js-yaml` is
  the only package whose version changed, and no package was added or removed.
- **AC-4** — Given the updated packages, when the checks of oms-ui, the knowledge base and the spec tooling
  run (`spec verify`), then all of them exit 0.
- **AC-5** — Given the current knowledge base, when `okf-check` runs before and after the update, then both
  runs print the same result.

After the push, GitHub closes the two alerts by itself. That is checked then and reported; it cannot be
evidence for the gate, which comes before the push.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-ui, oms-knowledge-base (its checks cover `tools/okf-check`), spec-tooling (one of its tests loads `js-yaml` from `tools/okf-check`) |
| Contracts (OpenAPI / Avro) | None |
| Data (tables, migrations) | None |
| Events / Kafka topics | None |
| Consumers (oms-ui, downstream) | None at runtime. Every checkout needs `npm ci` in both folders after the change |
| Knowledge base | None: no page changes |

## Open Questions

- [resolved] Why does no criterion use `npm audit`? → On 2026-12-30 it does not report this advisory for the
  affected version yet, so a clean result would prove nothing. The installed version does.
- [resolved] Version 4.3.3 or 5? → assumption: 4.3.3. It is the smallest step, and both version ranges in use
  allow it.
