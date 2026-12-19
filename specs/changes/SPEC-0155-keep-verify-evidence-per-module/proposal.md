# Proposal — SPEC-0155: Keep verify evidence per module

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

`spec verify` runs the verify commands of every module a ticket affects: its own modules plus the
modules their `impacts` lists name in `specs/config.json`. It runs them one after another and then
records one fingerprint over all of them in `evidence/last-run.json`. Any change in any of those
modules after a run therefore makes the whole run stale. The verify gate then refuses until every
module has run again, oms-core included.

This costs a lot of time:
- oms-core's `./gradlew check` takes 7.7 minutes at the median and 15 minutes at the 90th
  percentile.
- The spec process analysis of 2026-12-17 counted 371 verify runs for 137 tickets, almost three
  per ticket. Most re-runs follow a review fix or a documentation edit in one module.
- Of the 141 runs still on disk, 106 cover more than one module. In those, the largest module
  takes 91% of the run time at the median. A fix in `oms-knowledge-base` alone still re-runs
  oms-core's whole suite.

Who it affects: the agent and the developer waiting at the verify stage, and the people running
several tickets in parallel, since a verify run holds the machine for its whole length.

If we do nothing, every review round costs a full run, and verification stays the slowest stage.

## What Changes

- **Evidence per module.** `evidence/last-run.json` records, for each module, the fingerprint of
  that module's files, the verify commands it ran, their exit codes and when they ran.
- **Freshness per module.** Evidence is fresh when every affected module's own fingerprint still
  matches. The verify gate and `status` name the stale modules instead of calling the whole run
  stale.
- **Re-run only what changed.** `spec verify <id>` runs a module's commands again only in these
  cases:
  - it has no passing record;
  - its fingerprint or its configured commands changed;
  - it consumes a module that runs again (through `impacts`).

  Every other module keeps its earlier passing result, which the run output and the evidence mark
  as reused. `spec verify <id> --all` runs everything, as today.
- **Independent modules run at the same time.** Modules not related through `impacts` run
  concurrently, up to a limit set in `specs/config.json`. Modules marked there as sharing a build
  never run at the same time, nor do a consumer and the module it consumes.
  - The console prints each command's result as it finishes.
  - The progress (SPEC-0154) shows every running command.
- The policy check still runs on every `spec verify`.
- `status --json` keeps its `evidence` fields (`result`, `ranAt`, `modules`, `fresh`,
  `coversModules`) with the same meaning. It adds the stale modules and, per module, whether its
  result was run or reused.
- Evidence written before this change still counts: such a ticket is fresh or stale as today, and
  its next `spec verify` runs every module.
- `last-run.json` gains fields. The developer cockpit reads evidence only through `status --json`,
  so it is not broken.

## Scope

### In scope

- Per-module fingerprints, per-module freshness, selective re-runs and `--all`, in
  `specs/tools/spec.mjs`.
- Concurrent runs of independent modules, a concurrency limit, and the shared-build marking in
  `specs/config.json`. In oms, the Gradle modules share the composite build through
  `oms-contracts`.
- Progress and status output for several running commands at once.
- The engine's tests; `specs/README.md`, the spec-verify skill and the knowledge-base delivery
  page; the sibling repositories' installed engine.

### Out of scope

- Reusing evidence across tickets. A ticket's own earlier run is the only source.
- Splitting a module's own commands (for example oms-core's test tasks) or speeding up Gradle
  itself.
- A per-command history for better time estimates (a SPEC-0154 follow-up).
- Showing the per-module evidence in the developer cockpit (a cockpit ticket if wanted).
- A queue that runs verify for several tickets in turn (SPEC-0158).

## Acceptance Criteria

The tests use a temporary repository whose modules' verify commands record when they run.

- **AC-1** — Given a ticket with modules A and B, neither impacting the other, whose
  `spec verify` passed, when a file in B changes and `spec verify` runs again, then:
  - only B's commands run;
  - A's commands do not start;
  - the run output and `last-run.json` mark A as reused, with its earlier run time;
  - the run passes, and `status --json` reports the evidence as fresh.
- **AC-2** — Given modules A and B where A's `impacts` lists B and a passing run, when a file in A
  changes and `spec verify` runs, then the commands of both A and B run. When instead only B
  changes, then only B's commands run.
- **AC-3** — Given a passing run, when a module's configured verify commands change in
  `specs/config.json`, then the next `spec verify` runs that module's commands. And when a module's
  last result failed, then the next `spec verify` runs it again, even though none of its files
  changed.
- **AC-4** — Given a passing run, when `spec verify <id> --all` runs, then every module's commands
  run, and none is marked reused.
- **AC-5** — Given a passing run, when a file in module B changes, then:
  - `status --json` has `evidence.fresh` false and lists B, and only B, as stale;
  - `spec advance` at the verify stage fails with an error naming B;
  - after `spec verify` runs again, the evidence is fresh.
- **AC-6** — Given two independent modules whose commands each take at least 2 seconds and a
  concurrency limit of 2, when `spec verify` runs, then their commands overlap in time. Given two
  modules marked as sharing a build, or related through `impacts`, then their commands do not
  overlap, and a consumer's commands start only after the commands of the module it consumes have
  ended. Given a limit of 1, then no commands overlap.
- **AC-7** — Given two commands running at the same time, when `spec status <id>` and
  `status --json` are read, then both commands are shown as running, each with its module, elapsed
  time and log. When the run ends, then no command is shown as running.
- **AC-8** — Given a ticket whose `last-run.json` was written before this change (one fingerprint,
  no per-module records), then:
  - `status --json` reports it fresh or stale exactly as the previous engine did;
  - the verify gate accepts it when it is fresh;
  - its next `spec verify` runs every module.
- **AC-9** — Given the repository after this change, when `node --test` runs in `specs/tools` and
  `spec install --check` runs for `../developer-cockpit` and `../knowledge-server`, then:
  - all tests pass, and both checks report no drift;
  - `specs/README.md` and the spec-verify skill describe re-running only changed modules, `--all`
    and the concurrency settings;
  - `oms-knowledge-base/delivery/spec-driven-development.md` says that verify re-runs only the
    modules that changed.

## Impact

| Area | Impact |
|---|---|
| Modules | spec-tooling (`specs/tools`, `specs/config.json`); oms-knowledge-base (delivery page); the siblings' installed engine |
| Contracts (OpenAPI / Avro) | none |
| Data (tables, migrations) | `evidence/last-run.json` gains per-module records (additive; older files still read) |
| Events / Kafka topics | none |
| Consumers (oms-ui, downstream) | developer cockpit: reads `status --json` `evidence`, unchanged fields, new ones ignored |
| Knowledge base | `oms-knowledge-base/delivery/spec-driven-development.md`; `specs/README.md`; spec-verify skill |

## Open Questions

- [resolved] Which earlier result may a module reuse? → assumption: only this ticket's own latest
  passing record for that module, matched on the module's fingerprint and its configured commands.
  Nothing from other tickets.
- [resolved] Does reused evidence expire? → assumption: no. The fingerprint covers the module's
  content, so a change that arrives from main (a pull) makes the module stale as today, and
  `--all` is there when in doubt.
- [resolved] Default concurrency limit? → assumption: 2, set in `specs/config.json`, where 1 means
  one module at a time. The limit is cheap to change.
- [resolved] Can the Gradle modules run at the same time? → assumption: no. They share the
  `oms-contracts` included build and the Gradle daemon, so in oms they are marked as sharing a
  build. Concurrency in oms then pairs one Gradle module with the Node modules (knowledge base,
  mission-control, spec-tooling).
  - oms-ui counts as a Gradle module, because one of its commands runs Gradle.
- [resolved] Does a consumer re-run when the module it consumes was reused? → no. It re-runs only
  when it changed itself, or when a module it consumes runs again.
- [resolved] Does the policy check get reused? → no. It is quick and covers the whole diff, so
  every `spec verify` runs it.
