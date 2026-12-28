# Design — SPEC-0180: Rename the org.example packages to org.omslab

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

The old name stands in about 1,100 tracked files; 891 of them also have it in their path. Counted on
2026-12-28, without the records of the past and `openwiki/`, it is followed by exactly these segments:
`oms`, `omsui`, `common`, `kafka`, `price`, `simulator`, `streaming`, `archfixtures`, plus `Boom` (an
invented exception class in tests) and the bare name. It appears as `org.example` and
`org/example`. (Corrected in the code review: `CommandRoutingStructureTest` holds it as an escaped regular
expression, and two architecture diagrams in capitals. All three are changed by hand.)

Places where the name has an effect at run time or in a check:

- **Avro.** `AvroPayloadCodec.MESSAGE_PACKAGE` (oms-core, `mapper/`) lets the outbox decode only classes
  of the message package. `SchemaRegistrar.MSG` (oms-contracts, `src/registry`) builds the subjects
  `commands-<full record name>`. The generated classes get their package from the `namespace` of the
  38 `.avsc` files, and consumers with `specific.avro.reader: true` find a class by the full name in the
  writer's schema.
- **Spring and JPA.** `OmsApplication` scans packages by name; the JPQL in `OrderRepository` and
  `ExecutionRepository` names enums by their full class name.
- **JUnit.** `oms-core/src/test/resources/META-INF/services/org.junit.jupiter.api.extension.Extension`
  names `TestTierGuard`. If the name were wrong, JUnit would fail to load it.
- **Architecture rules.** `ArchitectureRules` names packages and exempt classes as strings.
- **Gradle.** Group `org.example.oms` in six modules, `org.example` in oms-ui; dependencies such as
  `org.example.oms:oms-contracts`, which the composite build replaces by the module itself.
- **Workflow.** 12 patterns in `specs/config.json` → `reviews.securityPaths` and 4 in
  `specs/policies/rules.json`. A pattern that matches nothing would silently switch a check off.

**Avro does not see the break.** Checked on 2026-12-28 with Avro 1.12.1: for all 20 baseline schemas,
the renamed schema as reader and the old one as writer are COMPATIBLE, because the check compares only
the short record name. The Schema Registry therefore accepts the new event schemas next to the old
ones. A service still cannot read an old message, because the class the message names is gone.

Closest example: SPEC-0179's test in `tools/docs-check/test/repo.test.mjs`, which guards that an old
name does not come back.

## Approach

One script makes the whole rename, and a second check proves that nothing else changed. The script
stays in the scratchpad; this section is its specification.

**1. Files.** All tracked files, except `specs/archive/`, `specs/changes/`, `specs/evals/`,
`openwiki/`, `oms-knowledge-base/architecture/assessments/`,
`oms-knowledge-base/delivery/reviewer-eval-reports/`, `oms-knowledge-base/log.md` and binary files.

**2. Content, in this order.** The order matters: the first rule must see the coordinates before
rule 3 turns them into a package, and `omsui` must go before `oms`.

| # | Old | New |
|---|---|---|
| 1 | `org.example.oms:` (a Gradle coordinate) and, in `build.gradle`, `group = 'org.example.oms'` or `'org.example'` | `org.omslab:` and `group = 'org.omslab'` |
| 2 | `org.example.omsui`, `org/example/omsui` | `org.omslab.ui`, `org/omslab/ui` |
| 3 | `org.example.oms`, `org/example/oms` (then no letter or digit) | `org.omslab.core`, `org/omslab/core` |
| 4 | `org.example`, `org/example` | `org.omslab`, `org/omslab` |

**3. Paths.** `git mv` per source root: `org/example/omsui` → `org/omslab/ui`, `org/example/oms` →
`org/omslab/core`, and every other directory to the same name under `org/omslab`.

**4. By hand**, because the script cannot know them:

- knowledge base: front matter `updated` of each changed page, and the pages under Knowledge Base Updates;
- `CommandRoutingStructureTest` (an escaped pattern, which now also checks itself against real class names) and two diagrams;
- the new tests (Test Strategy), which build the old name from two parts so that they do not match AC-1.

**5. Generated code.** The OpenAPI generator does not delete old output, so `build/generated` would
hold both packages. Each module is cleaned once (`./gradlew clean`) before the first build.

**The proof that the diff is mechanical.** A check applies the rules above to every file of the commit
before the change and compares the result with the working tree. Each file must be equal, byte for byte,
except those of step 4, which the check lists. The code review then reads the rules and that list
instead of 1,100 files.

**When.** After SPEC-0179 is committed, and only while `git status` shows no uncommitted code of
another ticket. If there is any, the ticket waits.

## Contract Changes

**BREAKING** — the `namespace` of all Avro records:

```diff
-  "namespace": "org.example.common.model.msg",
+  "namespace": "org.omslab.common.model.msg",
```

- Record names, fields, types, defaults and enum symbols stay the same.
- The subjects of commands change with the record name: `commands-org.example.common.model.msg.<X>` →
  `commands-org.omslab.common.model.msg.<X>`. The three event subjects (`oms_orders-value`,
  `oms_executions-value`, `oms_order_executions-value`) keep their names.
- OpenAPI files: no change, they do not hold the name. Only `modelPackage` and `apiPackage` in the
  Gradle files change.
- Consumers that break: oms-core, oms-streaming-service and oms-exchange-simulator, which are all
  rebuilt and restarted together. oms-ui and mission-control read JSON and are not affected.

## Data & Persistence

No changelog: no table, column or constraint changes. `outbox.payload_type` gets the new names in new
rows. Old rows are not migrated.

Only the volumes `postgres` and `postgres-replica` hold old names; `price-data`, `grafana-storage` and
`pgadmin` do not and are kept. The broker and the registry have no volume, so their data goes with
their containers. The reset, run once by the maintainer or with their go-ahead:

```bash
./gradlew buildAll        # the images copy the jars from build/libs, so build them first
docker compose --profile two-instances down
docker volume rm oms_postgres oms_postgres-replica
docker compose up -d --build
```

If the reset is forgotten, an unpublished outbox row with an old name is refused, retried for the retry window, then
dead-lettered and parked. It is never published to its topic (AC-6).

Rollback: revert the commit, and reset the same volumes again.

## Events & Messaging

Topics, keys, headers, consumer groups and `order_events` are unchanged. The relay treats a row with an
old `payload_type` as it treats any type outside the message package today: `AvroPayloadCodec` throws, so
there is nothing to send. The error policy counts this `IllegalStateException` as retryable: the row
waits, with back-off, until the retry window (2 minutes) is over, and is then dead-lettered and parked.
No code changes for this; a test is added. (Corrected during implementation: the first version said that
the row is parked at once.)

## Domain, State & Orchestration

None — no state, transition, task, validation or error response changes.

## Alternatives & Decisions

- **D1 — One scripted rename in one commit.** Rejected: one commit per module. The modules compile
  against each other's packages, so the commits in between would not build.
- **D2 — The script is not committed.** It runs once. Its rules are above, and the proof can be
  repeated from them.
- **D3 — The compatibility baselines get the new namespace** (`oms-contracts/src/test/resources/compat`).
  They then describe the first release under the new name, and AC-1 needs no exception. The comparison
  with the old baselines (AC-4) is made once, from git, and recorded in `verification.md`. Rejected:
  keeping the old ones. The tests would stay green, since Avro ignores the namespace, and would seem to
  promise a compatibility that does not exist.
- **D4 — No alias for the old namespace.** Avro `aliases` could let new classes read old data, but the
  classes are looked up by the writer's name before aliases apply, and no old data has to be kept.
- **D5 — The run on an empty stack uses a Compose project of its own** (`docker compose -p`, with an
  override file in the scratchpad that removes the fixed container names and gives the images their own
  tags). It starts with empty volumes of its own and leaves the maintainer's containers and volumes
  alone. Only what the run needs is started: PostgreSQL, broker, registry, Keycloak and the five OMS
  services, without the replica, `oms-query`, Control Center and the observability stack, because the
  laptop has little memory. Afterwards only this project is removed.
- **D6 — Import order is left as the script leaves it.** `core` sorts differently from `oms`, but no
  check enforces an order, and sorting would hide the mechanical diff.
- **D8 — Two shared workflow files change in the sibling repositories** (added during implementation, agreed
  by the maintainer on 2026-12-28). `specs/templates/tasks.md` and `specs/README.md` must be identical in
  `developer-cockpit` and `knowledge-server`, and a test compares them. The proposal put both repositories
  out of scope and missed this. One example line per file changes there; the maintainer commits it.
- **D7 — P-04 exception.** See Policy Compliance.

No dependency is added. The build changes only in names.

## Risks & Mitigations

| Risk | Mitigation |
|---|---|
| A name in a string is missed and fails only at run time | AC-1 searches everything; the integration tests and the run on an empty stack use the JPQL, the scans and the codec |
| A pattern in a test or script matches nothing after the rename and so passes | the AC-1 check also finds escaped forms; the guard checks its own pattern |
| An architecture rule or path pattern matches nothing and so passes | ArchUnit fails a rule that matches no class, and `archfixtures` proves that each rule reports; AC-7 compares the matches before and after |
| Tests are silently lost in the move | test counts and names are compared with the run before the change (AC-2) |
| Old generated classes hide a missed name | `clean` in every module first; CI builds from a clean checkout after the push |
| Someone keeps old volumes, and the registry does not warn | the reset is described in the stack page and the log entry; the relay refuses old rows (AC-6) |
| Another session edits files during the rename | start only with a clean tree; one ticket at a time |
| The IDE still shows old classes from `bin/` | those folders are not tracked; the hand-over says to refresh the Gradle projects |
| `git log` seems to stop at the rename | almost every file stays more than 90 % the same, so `git log --follow` and `git blame` find the history |

## Test Strategy

AC-3 and AC-4 compare two versions, which no permanent test can do. They are checked by scripts against
the commit before the change, and the output is recorded in `verification.md`.

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | unit (Node) | `tools/docs-check/test/repo.test.mjs` "the placeholder package name is gone" (new) | no tracked file outside the records of the past and `openwiki/` holds the old name in its content or path, in any case and also escaped |
| AC-2 | all Gradle suites | `./gradlew check` in each module, `./gradlew checkAll`; script comparing the JUnit XML | all pass; the same test names after applying the rename rules, plus the new tests; no more skipped |
| AC-3 | script | schema comparison with the commit before the change | each old `.avsc` with the namespace replaced equals the new file; no OpenAPI file changed |
| AC-4 | unit, script | `SchemaRegistrarTest` (existing), `CommandCompatibilityTest` (existing); script old writer → new reader; `./gradlew registerSchemas` against the empty registry | registration succeeds and gives all subjects; the compatibility result is recorded (expected: COMPATIBLE, see Context) |
| AC-5 | e2e | `oms-ui/frontend/e2e/order-fill.spec.ts` (existing) for the UI path; script that creates an order over REST, waits for FILLED and queries the outbox and dead-letter topics | order FILLED and shown in the streaming blotter; no dead letter; every `payload_type` starts with the new package |
| AC-6 | unit | `OutboxRelayTest#aRowOfTheFormerMessagePackageIsRefused` (new); `AvroPayloadCodecTest#refusesTypesOutsideTheMessagePackage` (extended) | the publisher is never called for the row; it fails with "Payload type outside …", and is parked once the retry window is over |
| AC-7 | unit (Node), script | `specs/tools/reviews.test.mjs` "every security-relevant path of this repository matches a file" (existing) and the same for `rules.json` (new); script comparing the matches | every pattern that matched before matches the renamed files |
| AC-8 | tooling | `okf-check`, `check-kb-refs`, `docs-check` | no error |

The first pattern of `rules.json` forbids generated models outside `oms-contracts` and is meant to match
nothing. The new test asserts that and requires a match for the three others.

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | comply | Schemas change in `oms-contracts` only |
| P-02 | Specification before code, generated models only | comply | Namespace and package settings change first; the models are generated again |
| P-03 | Never edit generated code | comply | Generated output is cleaned and rebuilt, not edited |
| P-04 | Contracts evolve compatibly | exception | A new namespace renames every record, which the policy forbids. Accepted once: the maintainer confirmed that no data is kept, every consumer is in this repository and restarted together, and the cost grows with each ticket. Marked BREAKING, consumers listed |
| P-05 | Every state change is recorded in the event log | n/a | No state change is touched |
| P-06 | Kafka only through the transactional outbox | comply | The relay is unchanged; its architecture rule names the renamed classes |
| P-07 | Schema changes through new Liquibase changesets | n/a | No database schema change; applied changelogs do not hold the name and are not edited |
| P-08 | Concurrency and idempotency are explicit | n/a | No behaviour change |
| P-09 | Commands and queries stay separate | comply | Same structure under new names; the architecture rule is renamed with it |
| P-10 | State transitions go through the state machine and task pipeline | comply | Unchanged; the architecture rule is renamed with it |
| P-11 | Layering and conventions | comply | The policy's text gets the new package pattern `org.omslab.<module>.<layer>`; the layers stay |
| P-12 | Jackson 3 only | comply | No import changes besides the project's own packages |
| P-13 | Errors and validation follow the framework specs | n/a | No error response changes |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | The AC-1 and AC-7 tests are written first (AC-1 fails before the rename); AC-3 and AC-4 by script, as explained above |
| P-15 | Observability | comply | Logger names follow the packages, and the log levels in the `application*.yml` files are renamed; metrics, dashboards and alerts do not use the name |
| P-16 | Security | comply | The security paths are renamed and AC-7 proves that they match; the codec's allow-list stays as narrow as before |
| P-17 | Simplicity and dependencies | comply | No dependency, no fallback for old names |
| P-18 | Modules build standalone | comply | Each module is built and checked alone (AC-2) |
| P-19 | Documentation follows behaviour | comply | See below |

## Knowledge Base Updates

- About 115 pages: class names and paths by the script, and `updated` set.
- `infrastructure/local-docker-stack.md`: a short section on resetting the database volumes, and when
  it is needed.
- `architecture/patterns/service-template.md`: the group and package a new service uses.
- `log.md`: an entry under the day of the change, with the mapping and the reset. The page stays out of
  the script because older entries keep the old name; the new entry says "the placeholder package".
- Outside the knowledge base, by the script: `CLAUDE.md`, `cockpit.yaml`, `specs/project.md`,
  `specs/README.md`, `specs/templates/tasks.md`, `specs/policies/architecture-policies.md` and the
  module READMEs.
