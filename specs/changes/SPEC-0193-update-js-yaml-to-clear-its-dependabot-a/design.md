# Design — SPEC-0193: Update js-yaml to clear its Dependabot alerts

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

- `tools/okf-check` depends on `js-yaml` `^4.1.0`, locked at 4.3.2. `okf-check.mjs` parses the front matter with
  `yaml.load`.
- `oms-ui/frontend` gets it through ESLint: `@eslint/eslintrc` asks for `^4.3.2`, locked at 4.3.2.
- `specs/tools/ci-workflow.test.mjs` loads `js-yaml` from the `node_modules` of `tools/okf-check`.
- The closest example is SPEC-0192, which updated `minimatch` and `hono` in the lock files the same way.

I tried the update in a scratch copy on 2026-12-30: `npm ci` works in both folders, both install 4.3.3, and
`okf-check` prints exactly the same output for the knowledge base as with 4.3.2.

## Approach

In `oms-ui/frontend` and in `tools/okf-check`, with npm 10:

1. `npm update js-yaml --package-lock-only`
2. `npm ci`

Only the two `package-lock.json` files change. In oms-ui npm also moves the entries of `js-yaml` and its dependency
`argparse` from below `@eslint/eslintrc` to the top level. No package is added or removed by that, and `argparse`
keeps its version.

## Contract Changes

None — no OpenAPI or Avro contract is involved.

## Data & Persistence

None — nothing is stored.

## Events & Messaging

None — no events, messages or topics.

## Domain, State & Orchestration

None — no order state or validation.

## Alternatives & Decisions

- **Decision — lock files only.** Raising the range in `tools/okf-check/package.json` to `^4.3.3` was rejected:
  `npm ci` installs what the lock file says, and `tools/docs-check` keeps `^4.1.0` with 4.3.3 as well.
- **Decision — 4.3.3, not 5.** Version 5 is a major version, and ESLint's range does not allow it.
- **Decision — no permanent test for the version.** Dependabot watches the lock files.

## Risks & Mitigations

- **The new version parses something differently.** The output of `okf-check` for the whole knowledge base is
  compared before and after, and its test suite runs.
- **Another session uses the same checkout.** `npm ci` replaces `node_modules`, so a check that another session runs
  in these folders at that moment would fail for a few seconds. A test file in `tools/okf-check` is being edited by
  another session; it is not touched and not committed with this ticket.

## Test Strategy

| AC | Level | Test | What it asserts |
|---|---|---|---|
| AC-1 | command | `npm ci`, then `npm ls js-yaml --all` in oms-ui/frontend | Only 4.3.3 or a later 4.x is listed; before the change it is 4.3.2 |
| AC-2 | command | `npm ci`, then `npm ls js-yaml --all` in tools/okf-check | As AC-1 |
| AC-3 | command | A one-off script compares the name and version of every package in both lock files with `HEAD` | The only difference is `js-yaml` 4.3.2 → 4.3.3 |
| AC-4 | unit | `spec verify`: the oms-ui tests, lint and `./gradlew check`; the okf-check and docs-check suites; the spec tooling suites, with `ci-workflow.test.mjs` | All exit 0 |
| AC-5 | command | `node tools/okf-check/okf-check.mjs oms-knowledge-base` directly before and after the update, compared with `cmp` | The outputs are identical |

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
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | The existing suites cover both uses of `js-yaml`; the version and lock file checks are commands with a pass or fail result. No new behaviour needs a new test |
| P-15 | Observability | n/a | No service code |
| P-16 | Security | comply | Removes a known vulnerability; no secrets, no install script |
| P-17 | Simplicity and dependencies | comply | No new dependency, one version changes; decisions above |
| P-18 | Modules build standalone | comply | `spec verify` runs all three modules |
| P-19 | Documentation follows behaviour | comply | See Knowledge Base Updates |

## Knowledge Base Updates

None — no page names a `js-yaml` version, and no behaviour changes.
