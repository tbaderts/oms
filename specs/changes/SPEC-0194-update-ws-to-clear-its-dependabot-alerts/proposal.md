# Proposal — SPEC-0194: Update ws to clear its Dependabot alerts

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

On 2026-12-30 at 21:17 UTC an advisory was published for `ws` (GHSA-w7p6-25gg-jppr, high): the other end of a
WebSocket connection can crash the process with specially timed frames. It affects availability only.
Versions 8.0.0 to 8.23.1 are affected; 8.23.2 has the fix.

Dependabot opened two alerts:

| Where | Installed | Comes from | Used for |
|---|---|---|---|
| `mission-control` | 8.22.2 | jsdom | Tests, development only |
| `oms-ui/frontend` | 8.23.1 | jsdom | Tests, development only |

No code of either module imports `ws`, and it is not part of the built applications, so the practical risk is
low. While the alerts are open, a more important one is easier to miss.

## What Changes

- Both modules install a `ws` version without this vulnerability.
- Nothing changes for users of the OMS UI or Mission Control.

## Scope

### In scope

- The `ws` version that `mission-control` and `oms-ui/frontend` install.

### Out of scope

- jsdom itself, and the alerts for `parse5` and `semver` that Dependabot dismissed by its own rule.
- All other updates, and a change to how such updates are made (for example Dependabot pull requests).
- The timing test in `mission-control/test/server/LoadGenerator.test.ts` that fails on a busy machine.
- The sibling repositories developer-cockpit and knowledge-server.

## Acceptance Criteria

- **AC-1** — Given a clean install from the lock file of `mission-control`, when `npm ls ws --all` runs, then
  every listed `ws` is 8.23.2 or a later 8.x version.
- **AC-2** — Given a clean install from the lock file of `oms-ui/frontend`, when `npm ls ws --all` runs, then
  every listed `ws` is 8.23.2 or a later 8.x version.
- **AC-3** — Given the updated lock files, when they are compared with the previous ones, then `ws` is the
  only package whose version changed, and no package was added or removed.
- **AC-4** — Given the updated packages, when the checks of both modules run (`spec verify`: tests, type
  check, lint and the Gradle check), then all of them exit 0.
- **AC-5** — Given the updated packages, when `npm run build` runs in each module, then it exits 0.

After the push, GitHub closes the two alerts by itself. That is checked then and reported; it cannot be
evidence for the gate, which comes before the push.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-ui, mission-control |
| Contracts (OpenAPI / Avro) | None |
| Data (tables, migrations) | None |
| Events / Kafka topics | None |
| Consumers (oms-ui, downstream) | None at runtime. Every checkout needs `npm ci` in both modules after the change |
| Knowledge base | None: no page changes |

## Open Questions

- [resolved] Which version? → assumption: the newest 8.x, 8.23.4 today. It is in jsdom's range (`^8.18.0`) and
  also covers the two older `ws` advisories that Dependabot dismissed.
- [resolved] Why does no criterion use `npm audit`? → It does not report a new advisory right away, so a clean
  result would prove little. The installed version does.
