# Design — SPEC-0121: Run the KB checks in spec verify (TD-14)

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

**How `spec verify` runs a module's checks.** `specs/tools/spec.mjs` (around line 859) runs each
string in `CONFIG.modules[m].verify`:
- with `cwd = path.join(ROOT, mc.cwd || m)`, so `oms-knowledge-base` runs in `oms-knowledge-base/`;
- through `spawnSync(cmd, { shell: true })`;
- logging to `evidence/<module>-<n>.log`;
- failing verify on a non-zero exit.

Today `"oms-knowledge-base": { "verify": [] }`.

**The checks.** All five pass when run from `oms-knowledge-base/`:

| Check | What it is | Exit codes |
|---|---|---|
| `okf-check` | `tools/okf-check/okf-check.mjs <bundle>` | 0 clean (warnings allowed), 1 errors |
| okf-check tests | `npm test` in `tools/okf-check` (`node --test`) | 66 tests |
| `check-kb-refs` | `tools/okf-check/check-kb-refs.mjs [repoRoot]`, dangling `oms-knowledge-base/…` references | 0 or 1 |
| docs-check | `tools/docs-check/docs-check.mjs [--root <dir>]`, with its config next to the script | 0 or 1 |
| docs-check tests | `npm test` in `tools/docs-check` | 15 tests |

The run in the proposal took 1, 28, 2, 0 and 6 s. js-yaml is resolved from the tools' `node_modules`
(CI runs `npm ci` for both).

**The template.** `specs/templates/design.md` line 10 says
`(e.g. \`oms-core/src/main/java/.../OrderAcceptCommandProcessor.java\`)`. That class is gone; the
accept and reject commands are handled by
`oms-core/src/main/java/org/example/oms/service/lifecycle/OrderLifecycleCommandProcessor.java`.

**The guard.** The hook denies agents `specs/config.json`, `specs/templates/**` and `ticket.md`.

**The closest existing example.** `specs/tools/ci-workflow.test.mjs`. It reads `specs/config.json`
and `.github/workflows/build.yml` and asserts how they relate. It takes js-yaml from okf-check's
dependencies and is marked OMS-only ("`spec install` does not copy this file"). The new test
follows it.

**Docs.**
- `oms-knowledge-base/delivery/ci-cd.md:59` says "none configured … run by hand (TD-14)".
- The register's TD-14 row says the same.

## Approach

**1. The patch.** `specs/changes/SPEC-0121-…/gate-config.patch`, a unified diff that `git apply`
accepts from the repository root. It changes two things.
- In `specs/config.json`:

```json
"oms-knowledge-base": {
  "verify": [
    "node ../tools/okf-check/okf-check.mjs .",
    "npm --prefix ../tools/okf-check test",
    "node ../tools/okf-check/check-kb-refs.mjs ..",
    "node ../tools/docs-check/docs-check.mjs --root ..",
    "npm --prefix ../tools/docs-check test"
  ]
},
```

- In `specs/templates/design.md`, the example becomes
  `oms-core/src/main/java/.../service/lifecycle/OrderLifecycleCommandProcessor.java`.

To make the patch, write the two edited files into the scratchpad, then run
`git diff --no-index` against the originals and rewrite the paths to `a/specs/…` and `b/specs/…`.
`git apply --check` must accept it.

**2. The test.** `tools/docs-check/test/kb-gate.test.mjs`, OMS-only like `ci-workflow.test.mjs`:
- `the knowledge base module verifies with the KB checks`: `modules['oms-knowledge-base'].verify`
  deep-equals the five commands above, in order.
- `the fast KB checks pass from the module folder`: runs commands 1, 3 and 4 with
  `cwd = oms-knowledge-base`, `shell: true`, and asserts exit 0 for each. The two `npm test`
  commands run only in `spec verify`, which proves them (AC-5). Running them here would nest the
  same suites in spec-tooling's tests and add about 35 s.
- `a broken knowledge base fails the configured okf-check`:
  - copy `oms-knowledge-base` to a temporary directory;
  - append a link to `does-not-exist.md` in its `index.md`;
  - run the configured command 1, with `../tools/` rewritten to the absolute `tools/` path, and
    `cwd` set to the copy;
  - assert a non-zero exit and an `OKF-LINK` finding.
- `the design template names classes that exist`:
  - read `specs/templates/*.md`;
  - assert `OrderAcceptCommandProcessor` appears nowhere;
  - for each match of `oms-core/src/main/java/\S+?/(\w+)\.java`, assert a file `<Class>.java`
    exists under `oms-core/src/main/java`.

**3. The hand-off.** After tasks 1 and 2 (the test is red on the config and template cases), the
ticket blocks with: "Apply the gate config: `git apply specs/changes/SPEC-0121-…/gate-config.patch`,
then unblock." After the unblock, the test goes green and `spec verify` runs the new commands.

**4. Knowledge base.**
- The register: TD-14 moves to "Resolved since the reviews" with SPEC-0121. Re-stamp `updated`.
- `delivery/ci-cd.md:59`: the row lists the five commands that `spec verify` runs for
  `oms-knowledge-base`. Re-stamp `updated`.
- `log.md`: an entry.

| What Changes (proposal) | Where |
|---|---|
| The five checks in the module's `verify` | `gate-config.patch` → `specs/config.json` |
| The template's example | `gate-config.patch` → `specs/templates/design.md` |
| A test that pins both | `tools/docs-check/test/kb-gate.test.mjs` |
| TD-14 resolved, ci-cd.md current | the register, `delivery/ci-cd.md`, `log.md` |

## Contract Changes

None — no API or schema involved.

## Data & Persistence

None.

## Events & Messaging

None.

## Domain, State & Orchestration

None.

## Alternatives & Decisions

- **Decision: put the docs-check commands under `oms-knowledge-base`** (proposal).
  - Rejected: a separate `docs` module in `specs/config.json`. Tickets would have to name it, and
    docs-check is not code with its own tests in a module folder.
- **Decision: the test runs the fast checks itself and leaves the two `npm test` suites to verify.**
  - Rejected: running all five inside `node --test`. That nests test runners, and spec-tooling's
    verify would get about 35 s slower.
- **Decision: relative commands (`../tools/...`) from the module folder.** That is how
  `spec verify` runs them.
  - Rejected: giving `oms-knowledge-base` a `cwd` of `.`. `cwd` also decides which folders count as
    the module's for scoping, and `.` would make every file in the repository part of it.
- **Decision: a patch plus a block, not an agent edit.** The hook protects the gate config, and the
  goal says a human applies it.
- **Changed during implementation: the test lives in `tools/docs-check/test/kb-gate.test.mjs`, not `specs/tools/`**, because the hook denies agents on autopilot any edit to the spec tooling. It still runs in `spec verify`: `npm --prefix ../tools/docs-check test` is one of the five gated commands. Its "fast checks" case therefore runs inside that suite, which is harmless: the checks do not call the test suite back.
- No new dependency. The test uses Node built-ins, and js-yaml only through the existing helper
  pattern if it needs YAML (it does not).

## Risks & Mitigations

- **A fresh checkout without `npm ci` in `tools/`.** The two `npm test` commands then fail, and so
  does `docs-check.mjs` (js-yaml). The failure is loud: verify fails with "Cannot find package
  'js-yaml'". The test's message and `delivery/ci-cd.md` give the install command.
- **Verify gets slower** for every documentation ticket, by about 40 s. That is the point of the
  ticket; CI already spends the same time.
- **The OKF drift warnings** stay warnings: `okf-check` exits 0 with warnings, so they do not block.

## Test Strategy

| AC | Level | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | repo | `tools/docs-check/test/kb-gate.test.mjs#the knowledge base module verifies with the KB checks` | `verify` deep-equals the five commands |
| AC-2 | repo | `kb-gate.test.mjs#the fast KB checks pass from the module folder`, plus this ticket's `spec verify` evidence for the two npm suites | Each exits 0 with `cwd` = `oms-knowledge-base` |
| AC-3 | repo | `kb-gate.test.mjs#a broken knowledge base fails the configured okf-check` | Non-zero exit and an `OKF-LINK` finding on a copy with a dangling link |
| AC-4 | repo | `kb-gate.test.mjs#the design template names classes that exist` | No `OrderAcceptCommandProcessor`, and every `oms-core/src/main/java/...X.java` example exists |
| AC-5 | evidence | `spec verify SPEC-0121` → `evidence/oms-knowledge-base-{1..5}.log`; grep on the register and `delivery/ci-cd.md` | The five commands ran with exit 0. The register has no open `| TD-14 |` row, and ci-cd.md names the commands |

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No contract involved |
| P-02 | Specification before code, generated models only | n/a | No API or model |
| P-03 | Never edit generated code | comply | No generated file touched |
| P-04 | Contracts evolve compatibly | n/a | No contract |
| P-05 | Every state change is recorded in the event log | n/a | No order state |
| P-06 | Kafka only through the transactional outbox | n/a | No messaging |
| P-07 | Schema changes through new Liquibase changesets | n/a | No database |
| P-08 | Concurrency and idempotency are explicit | n/a | No runtime path |
| P-09 | Commands and queries stay separate | n/a | No OMS path |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No transition |
| P-11 | Layering and conventions | comply | The test follows `ci-workflow.test.mjs`: `node:test`, OMS-only, run by spec-tooling's `node --test` |
| P-12 | Jackson 3 only | n/a | No Java |
| P-13 | Errors and validation follow the framework specs | n/a | No error path |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | `kb-gate.test.mjs` is written before the patch is applied and fails on AC-1 and AC-4 until then; AC-5 is the verify evidence itself |
| P-15 | Observability | n/a | No telemetry |
| P-16 | Security | n/a | No auth or data exposure |
| P-17 | Simplicity and dependencies | comply | No new dependency; five existing commands are wired in |
| P-18 | Modules build standalone | n/a | No Gradle change |
| P-19 | Documentation follows behaviour | comply | `delivery/ci-cd.md`, the register and `log.md` are updated, and the template's example is corrected |

## Knowledge Base Updates

- `architecture/technical-debt/technical-debt-register.md`: TD-14 resolved.
- `delivery/ci-cd.md`: the knowledge-base row names the commands `spec verify` runs.
- `log.md`: a SPEC-0121 entry.
