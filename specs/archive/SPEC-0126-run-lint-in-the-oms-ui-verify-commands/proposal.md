# Proposal — SPEC-0126: Run lint in the oms-ui verify commands

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

`spec verify` runs each affected module's `verify` commands from `specs/config.json` and keeps
their logs as the ticket's evidence. For oms-ui those commands are `npm test` and
`..\gradlew.bat -p .. check`:
- **The gradle check** builds the SPA (`buildReact`: `tsc --noEmit` and `vite build`).
- **ESLint** (`npm run lint`, `eslint src`) is not run by either. A lint error in oms-ui therefore
  passes verify, and the evidence cannot show that lint was clean.

The SPEC-0125 reviewer flagged this (finding 5). Lint ran there only by hand, and the plan's "lint
passes" claim had no evidence behind it. If nothing changes, every oms-ui ticket repeats the gap,
and lint errors can reach `main`.

## What Changes

- The oms-ui module's verify commands in `specs/config.json` gain `npm run lint`, run in
  `oms-ui/frontend` like `npm test`. A lint error then fails `spec verify`, and the lint output is
  kept in `evidence/` like the other commands.
- `specs/project.md` says which checks verify runs for oms-ui, if it lists them.
- This is not a breaking change. It only adds a check; the current tree has 0 lint errors.

## Scope

### In scope

- Adding `npm run lint` to oms-ui's verify commands.
- A test pinning oms-ui's verify commands, so the check cannot silently disappear.

### Out of scope

- **Fixing the 8 existing lint warnings** (`react-hooks/exhaustive-deps` in `StreamingBlotter.tsx`
  and others). They are warnings, not errors, and stay allowed.
- **Making warnings fail** (`--max-warnings 0`).
- **Adding lint to the gradle build** (`oms-ui/build.gradle`) or to CI.
- **Lint for other modules,** such as mission-control.

## Acceptance Criteria

- **AC-1** — Given `specs/config.json`, when the oms-ui module's verify commands are read, then they
  are `npm test`, `npm run lint` and `..\gradlew.bat -p .. check`, run in `oms-ui/frontend`. A test
  in `specs/tools/spec.test.mjs` asserts this.
- **AC-2** — Given a ticket whose modules include oms-ui and a tree with no lint errors, when
  `spec verify` runs, then the lint command exits 0, its log is in the ticket's `evidence/`, and
  `evidence/last-run.json` lists it with exit code 0.
- **AC-3** — Given oms-ui source with a lint error, when the oms-ui lint verify command runs, then it
  exits non-zero, so `spec verify` fails. The existing tool test "a failing verify command fails
  verify" covers the second half; this AC needs proof that `npm run lint` itself exits non-zero on
  an error.
- **AC-4** — Given the current oms-ui source with its 8 lint warnings and no errors, when the lint
  verify command runs, then it exits 0. Warnings do not fail verify.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-ui (its verify commands). The edit is in `specs/config.json` and `specs/tools/spec.test.mjs`, the spec tooling |
| Contracts (OpenAPI / Avro) | none |
| Data (tables, migrations) | none |
| Events / Kafka topics | none |
| Consumers (oms-ui, downstream) | every later oms-ui ticket's verify runs lint, which adds about 10 s |
| Knowledge base | `delivery/spec-driven-development.md` or `specs/project.md`, if they list the oms-ui verify commands |

## Open Questions

- [resolved] Should lint warnings fail verify? → assumption: no. Only errors fail; the 8 existing
  warnings stay allowed (AC-4). Cheap to tighten later with `--max-warnings 0`.
- [resolved] Where in the order? → assumption: after `npm test` and before the gradle check, so a
  cheap, fast check fails early, before the slower build.
- [resolved] **How is it implemented, given that the deliverable is an edit to `specs/config.json`
  and `specs/tools/spec.test.mjs`?** While a ticket is on autopilot, the autopilot hook refuses edits
  to the gate config and the spec tooling. → assumption: autopilot runs the proposal, design and plan.
  The implement and verify stages then run without autopilot (`/spec-implement SPEC-0126`), and the
  requester reviews the diff. The alternative is that the requester makes the edit by hand.
