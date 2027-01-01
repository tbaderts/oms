# OMS

An Order Management System: event sourcing, CQRS, a transactional outbox to Kafka, contract-first
APIs. Java 25, Spring Boot 4.1, PostgreSQL, Kafka, React.

This file holds what every session needs. Details live in one place each:

| Topic | Where |
|---|---|
| Closest code examples, test commands, code generation, review hazards | `specs/project.md` |
| The spec workflow and its CLI | `specs/README.md` |
| Architecture rules P-01 to P-19 | `specs/policies/architecture-policies.md` |
| Domain, framework, patterns, decisions, infrastructure | `oms-knowledge-base/index.md` |
| Ports, containers, host-native runs | `oms-knowledge-base/infrastructure/local-docker-stack.md` |
| Dashboards, metrics, traces, alerts, runbooks | `oms-knowledge-base/infrastructure/observability.md` |

## Modules

| Module | Role |
|---|---|
| `oms-contracts` | The only copy of the OpenAPI specs and Avro schemas, and the models generated from them |
| `oms-kafka-errors` | The Kafka error policy (classify, retry, dead-letter), a library used by the Kafka services |
| `oms-core` | Command and query service: state machine, task pipelines, event log, outbox |
| `oms-streaming-service` | Kafka → RSocket streaming to the blotter |
| `oms-exchange-simulator` | A simulated venue |
| `oms-price-service` | Prices and reference data |
| `oms-ui` | React admin tool (`oms-ui/frontend`) |
| `mission-control` | Load runs and latency investigation (Node/React) |
| `oms-knowledge-base` | Specifications, decisions and how-tos |

The Gradle build is a composite: each module is its own build and must also build alone.

Two sibling repositories have their own tickets: `../developer-cockpit` (`DC-nnnn`) and
`../knowledge-server` (`KS-nnnn`). Ticket a change where its code lives.

## Spec-Driven Workflow

Non-trivial changes go through a ticket in `specs/changes/`: proposal → design → plan → implement →
verify. Each stage has a gate, run by `node specs/tools/spec.mjs` (`spec` below).

- **Follow the stage's skill.** Read `.claude/skills/spec-<stage>/SKILL.md` (propose, design, plan,
  implement, verify) when a ticket enters the stage. Read it again after a context compaction, and
  for each new ticket in a long session.
- **`/spec-run <id>`** drives a ticket through all stages. The proposal and the design stop for
  human approval.
- Never run `spec approve`, `spec request-changes` or `spec withdraw`; they are for humans.
- Change `ticket.md` and `evidence/` only through the CLI.

### Show progress while you work

The maintainer follows tickets live in the developer cockpit, which shows only what is on disk.
Progress written afterwards is invisible to them.

- **Tick each task as soon as its own `verify:` check passes**, before you start the next task.
  Several boxes go together only when one check run proved them all.
- **All boxes are ticked before you run `spec advance`.** A hook refuses a command that does both.
- **Run `spec step <id> <step>` when that step really starts**: `code-review`, `security-review`,
  `acceptance-review`, then after `spec verify` `trace`, `policy`, `write-up`. Never run several in
  one command or in a loop.
- **When you stop on a ticket**, its state on disk must be true: finished tasks ticked, and
  `spec block <id> "<reason>"` if you cannot go on.

## Knowledge Base

`oms-knowledge-base/` says what the OMS does and why. Code and tests are the truth for how it
behaves.

**Use it** before you design a change or answer a question about the domain or the architecture:
- Search with the `knowledge` MCP tools (`searchKnowledgeBase`, `readKnowledgeBase`) when they are
  connected. Otherwise start at `oms-knowledge-base/index.md` and grep the folder.
- Check that a thing is built before you rely on it: `maturity` on capabilities, `implementation` on
  requirements, the *Implementation status* note on specifications.
- Where a page and the code disagree, follow the code and correct the page, or tell the user.

**Update it** in the ticket that changes the behaviour (P-19), not afterwards:
1. List the pages in design.md → Knowledge Base Updates, give them a task in `tasks.md`, and add
   `oms-knowledge-base` to the ticket's modules, so that `spec verify` checks them.
2. Edit the existing page; one topic has one page. Set `updated` in its front matter.
3. For a new page, follow `oms-knowledge-base/okf-conventions.md` and link it from the folder's
   `index.md`. For a moved page, add the old id to `aliases`. Delete a superseded page.
4. For a notable change, add an entry under today's date at the top of `oms-knowledge-base/log.md`.
5. Run `node tools/okf-check/okf-check.mjs oms-knowledge-base` and
   `node tools/docs-check/docs-check.mjs`.

`openwiki/` is a generated code wiki. Never edit it by hand.

## Code rules

The policies hold the full rules. These are the ones most often relevant:

- **Contracts first.** Change `oms-contracts/src/main/{openapi,avro}`, then run
  `cd oms-contracts && ./gradlew build`. Never put contracts in another module, edit generated code,
  or hand-write a model that a contract covers.
- **State changes** go through the state machine and a task pipeline, and append to `order_events`.
  Kafka is reached only through the outbox.
- **Schema changes** are a new numbered Liquibase changelog. Never edit an applied one.
- **Never copy the Kafka error-policy classes** into a service; import `org.omslab.kafka.errors`.
- **Jackson 3** (`tools.jackson.databind`), not `com.fasterxml.jackson.databind`.
- **Tests first.** A test class that needs Docker carries `@Tag("integration")`.
- **Lombok** for boilerplate, **MapStruct** for entity-to-DTO mapping. Prefer editing an existing
  file to creating one, and the simplest code that works.

## Commands

```bash
./gradlew buildAll                      # every Gradle module: compile, package, unit tests (no Docker)
./gradlew checkAll                      # everything, oms-core integration tests included (Docker)
cd <module> && ./gradlew test --tests '<fully.qualified.ClassName>'
cd oms-core && ./gradlew integrationTest --tests '<fully.qualified.ClassName>'
cd oms-ui/frontend && npm test && npm run lint

./gradlew bootJarAll                    # the jars that the images copy; before every image build
docker compose up -d --build            # the whole stack, from the repository root
docker compose up -d --build oms-core   # rebuild and restart one service
```

- The `*.ps1` checks in `oms-core/scripts` need PowerShell (`pwsh` on Linux). If it is missing,
  report the check as not run.
- The `knowledge` MCP server runs from `../knowledge-server`; how to start it is in
  `oms-knowledge-base/tools/knowledge-server.md`. The `grafana` MCP server is part of the compose
  stack. Its `search_tempo_traces` returns nothing; `observability.md` has the query that works.

## Git Workflow

One maintainer, so all work happens on `main`: no feature branches, no pull requests.

- **A finished ticket** (`spec verify` passed, status `done`): commit it and push to `main` before
  you start the next one. One ticket per commit, without changes that are not the ticket's.
- **After each push,** run `node tools/ci-status/ci-status.mjs push <commit>` in the background and
  do not start the next ticket before it exits 0.
  - Exit 1, caused by your push: fix it, commit the fix with the same ticket id, push, and check
    again. No need to ask. After three failed fixes, stop and report.
  - Exit 1 for another reason (a flaky test, someone else's commit), or exit 2 (no result): tell the
    maintainer what it printed and ask how to go on.
- **Anything else:** commit only when the maintainer asks.
- **Before a commit,** check for secrets, build output and media.
- **Message:** Conventional Commits with the module as scope and the ticket id, for example
  `feat(oms-price-service): price service with static fallback (SPEC-0079)`.
- **A rejected push:** `git pull --rebase origin main`, then push again. Never force-push.
- **Several sessions share this checkout.** Leave alone changes you did not make.

<!-- OPENWIKI:START -->

## OpenWiki

@AGENTS.md

<!-- OPENWIKI:END -->
