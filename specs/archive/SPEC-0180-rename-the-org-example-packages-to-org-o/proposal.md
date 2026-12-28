# Proposal — SPEC-0180: Rename the org.example packages to org.omslab

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

All Java code lives under `org.example`, the placeholder that project generators fill in. It says
nothing about the project, and it is reserved for examples, so nothing under it could be published.
The project is now called OMSLab (SPEC-0179), and its packages should say so.

The name reaches further than source code. About 880 Java files carry it, and so do the Avro
namespaces, the Gradle groups, log settings, scripts, and the path patterns that decide which changes
get a security review. It is also stored: the outbox keeps the full name of each message class, and
every Kafka message refers to a schema that holds the old namespace. The cost of the change grows with
each ticket. It is lowest now, while the only installation is the local stack and the maintainer has
confirmed that no data has to be kept.

## What Changes

| Today | New |
|---|---|
| `org.example.oms` | `org.omslab.core` |
| `org.example.omsui` | `org.omslab.ui` |
| `org.example.common`, `.kafka`, `.price`, `.simulator`, `.streaming`, `.archfixtures` | the same name under `org.omslab` |
| Gradle group `org.example.oms` | `org.omslab` |

- **BREAKING** — The namespace of all Avro messages changes from `org.example.common.model.msg` to
  `org.omslab.common.model.msg`. Services built before and after the change cannot read each other's
  messages, so all services are rebuilt and restarted together.
- **BREAKING** — Existing local data cannot be used any more. Outbox rows, Kafka messages and
  registered schemas hold the old names, so the volumes of the local stack are removed once.
- The path patterns of the security review and the policy rules point at the new packages.

No endpoint, JSON field, topic, table, metric or business behaviour changes.

## Scope

### In scope

- Every Java package, Avro namespace and Gradle group, and the generated code that follows from them.
- Everything that refers to them: log settings, scripts, `cockpit.yaml`, `.vscode`, tests and their
  data, `specs/config.json`, `specs/policies/`, `specs/project.md`, `specs/templates/`, `CLAUDE.md`,
  module READMEs and knowledge base pages.
- Instructions for resetting the local stack.

### Out of scope

- Reading old data: no migration, and no fallback for the old names.
- Names of modules, containers, topics, tables and metrics.
- Moving classes between packages, or any other clean-up on the way. The diff stays mechanical.
- Records of the past, which keep the old name: `specs/archive/`, `specs/changes/`, the reviewer
  evaluation cases in `specs/evals/` (patches against old commits), the knowledge base's
  `architecture/assessments/`, `delivery/reviewer-eval-reports/` and `log.md`.
- `openwiki/`, which is generated and follows at its next run.
- `developer-cockpit` and `knowledge-server`. Their mentions of `org.example` are sample data.

## Acceptance Criteria

- **AC-1** — Given the tracked files other than the records of the past and `openwiki/` listed under
  Out of scope, when their contents and paths are searched for `org.example` and `org/example`, then
  there is no match.
- **AC-2** — Given a clean checkout, when each Gradle module is built and checked on its own and
  `./gradlew checkAll` runs from the root, then all pass, and each module runs as many tests as before
  the change, with no more skipped.
- **AC-3** — Given the Avro schemas before and after the change, when the old namespace is replaced by
  the new one in the old schemas, then they equal the new schemas; and the OpenAPI files differ in
  nothing but package names, if at all.
- **AC-4** — Given the new schemas as reader and the old ones as writer, when the schema registration
  checks them for compatibility, then its result is recorded as evidence, and registration into an
  empty registry succeeds.
- **AC-5** — Given an empty stack, when an order is created over REST and filled by the simulator, then
  the order reaches FILLED, the streaming service delivers it to a subscriber, no message lands on a
  dead-letter topic, and every `payload_type` that is set in the outbox starts with
  `org.omslab.common.model.msg.`.
- **AC-6** — Given an outbox row whose `payload_type` starts with `org.example.`, when the relay handles
  it, then it is refused as a type outside the message package and nothing is published for it.
- **AC-7** — Given `specs/config.json` and `specs/policies/rules.json`, when each path pattern is matched
  against the tracked files, then every pattern that matched a file before the change still matches
  the renamed file, so that changes to security code still call for a security review.
- **AC-8** — Given the knowledge base, when `okf-check`, `check-kb-refs` and `docs-check` run, then they
  report no error.

## Impact

| Area | Impact |
|---|---|
| Modules | every Gradle module, oms-knowledge-base, spec-tooling, mission-control |
| Contracts (OpenAPI / Avro) | the namespace of every Avro schema (**BREAKING**); fields and types unchanged |
| Data (tables, migrations) | no changelog; local volumes are removed once, by the maintainer or with their go-ahead |
| Events / Kafka topics | topics unchanged; existing messages and registered schemas are dropped with the volumes |
| Consumers (oms-ui, downstream) | all services are redeployed together; no consumer outside this repository is known |
| Knowledge base | about 100 pages that name a class or path; `log.md` gets an entry |

## Open Questions

- [resolved] Must existing Postgres or Kafka data survive? → No; the maintainer confirmed it on
  2026-12-28.
- [resolved] Why not `org.omslab.oms`? → assumption: it repeats itself, and `core` matches the module
  `oms-core`. Likewise `omsui` becomes `ui`.
- [resolved] When does it run? → assumption: after SPEC-0179, and while no other ticket has uncommitted
  code. It touches nearly every Java file, and several sessions share this checkout. SPEC-0176 is being
  implemented now and must be committed first. Plans of open tickets that name old paths (SPEC-0144,
  SPEC-0158, SPEC-0159) are read with the new prefix.
- [deferred] Is omslab.org registered? → safe to defer: the build does not need the domain. It has to
  be ours before anything is published to Maven Central under `org.omslab`.
