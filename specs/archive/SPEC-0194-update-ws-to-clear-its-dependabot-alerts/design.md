# Design — SPEC-0194: Update ws to clear its Dependabot alerts

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

- In both modules `ws` comes only through jsdom 26.1.0, which asks for `^8.18.0`. It is locked at 8.22.2 in
  `mission-control` and at 8.23.1 in `oms-ui/frontend`. No code imports it.
- The closest example is SPEC-0193, which updated `js-yaml` in the lock files the same way.

I tried the update in a scratch copy on 2026-12-30: npm 10 writes both lock files, `npm ci` works, and both modules
install 8.23.4. In each lock file only the version, address and hash of `ws` change. The npm 10 crash of SPEC-0192
did not occur. The test suites have not run with the new version yet.

## Approach

In `mission-control` and in `oms-ui/frontend`, with npm 10:

1. `npm update ws --package-lock-only`
2. `npm ci`

Only the two `package-lock.json` files change.

## Contract Changes

None — no OpenAPI or Avro contract is involved.

## Data & Persistence

None — nothing is stored.

## Events & Messaging

None — no events, messages or topics.

## Domain, State & Orchestration

None — no order state or validation.

## Alternatives & Decisions

- **Decision — the newest 8.x (8.23.4 in the trial).** Stopping at 8.23.2 was rejected: `npm update` takes the newest
  version in the range, and a pin to an older one would need an `overrides` entry that someone has to remove later.
- **Decision — lock files only.** jsdom's range already allows the version, so no direct dependency or override is
  added.
- **Decision — no permanent test for the version.** Dependabot watches the lock files.

## Risks & Mitigations

- **jsdom behaves differently with the new version.** Both test suites run on jsdom.
- **The timing test in `LoadGenerator.test.ts` fails on a busy machine**, with or without this change (SPEC-0192, F-1).
  If it fails, `spec verify` is repeated on a quieter machine; the test is not changed or skipped.
- **Another session uses the same checkout.** `npm ci` replaces `node_modules`, so a test run of these modules in
  another session at that moment would fail for a few seconds.

## Test Strategy

| AC | Level | Test | What it asserts |
|---|---|---|---|
| AC-1 | command | `npm ci`, then `npm ls ws --all` in mission-control | Only 8.23.2 or a later 8.x is listed; before the change it is 8.22.2 |
| AC-2 | command | `npm ci`, then `npm ls ws --all` in oms-ui/frontend | As AC-1; before the change it is 8.23.1 |
| AC-3 | command | A one-off script compares the name and version of every package in both lock files with `HEAD` | The only difference is `ws` |
| AC-4 | unit | `spec verify`: mission-control type check and tests; oms-ui tests, lint and `./gradlew check` | All exit 0 |
| AC-5 | command | `npm run build` in both modules | Exit 0 |

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No contract changes |
| P-02 | Specification before code, generated models only | n/a | No API or message changes |
| P-03 | Never edit generated code | comply | npm writes the lock files; no generated source is touched |
| P-04 | Contracts evolve compatibly | n/a | No contract changes |
| P-05 | Every state change is recorded in the event log | n/a | No order state |
| P-06 | Kafka only through the transactional outbox | n/a | No Kafka |
| P-07 | Schema changes through new Liquibase changesets | n/a | No schema |
| P-08 | Concurrency and idempotency are explicit | n/a | No commands or persistence |
| P-09 | Commands and queries stay separate | n/a | No oms-core code |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No order state |
| P-11 | Layering and conventions | n/a | No Java code, no new files in the modules |
| P-12 | Jackson 3 only | n/a | No Java code |
| P-13 | Errors and validation follow the framework specs | n/a | No API |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | The existing suites run on jsdom, which loads `ws`; the version, lock file and build checks are commands with a pass or fail result. No new behaviour needs a new test |
| P-15 | Observability | n/a | No service code |
| P-16 | Security | comply | Removes a known vulnerability; no secrets, no install script |
| P-17 | Simplicity and dependencies | comply | No new dependency, one version changes; decisions above |
| P-18 | Modules build standalone | comply | `spec verify` runs both modules |
| P-19 | Documentation follows behaviour | comply | See Knowledge Base Updates |

## Knowledge Base Updates

None — no page names a `ws` version, and no behaviour changes.
