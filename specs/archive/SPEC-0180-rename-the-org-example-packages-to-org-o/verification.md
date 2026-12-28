# Verification — SPEC-0180: Rename the org.example packages to org.omslab

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | No old name in contents or paths | `repo.test.mjs` "the placeholder package name is gone", in any case and also escaped. A replay of the rules on the base commit equals the working tree, except the files edited by hand | PASS |
| AC-2 | Every module and `checkAll` pass, same tests | Automated Evidence; `./gradlew checkAll` from the root. All seven Gradle modules together: 2697 tests, 0 failed, 5 skipped. Before the change: 2695 and 5. No test is gone; the two more are new. | PASS |
| AC-3 | Avro equal but the namespace, OpenAPI unchanged | Script against the base commit: 38 of 38 schemas equal after the replacement; no OpenAPI file changed | PASS |
| AC-4 | Compatibility recorded; an empty registry accepts all | Avro: 20 of 20 old schemas COMPATIBLE as writer. Real registry (level BACKWARD): 20 subjects registered into the empty one; the three event subjects then took the new schema as version 2 after the old one. The registry does not see the break | PASS |
| AC-5 | End to end on an empty stack | Compose project of its own, removed since: a REST order FILLED (100 of 100); `order-fill.spec.ts` passed, with the order FILLED in the streaming blotter; 0 records in 48 dead-letter partitions; every `payload_type` set was `org.omslab.common.model.msg.OrderExecution` | PASS |
| AC-6 | An old outbox row is refused | `OutboxRelayTest#aRowOfTheFormerMessagePackageIsRefused`, `AvroPayloadCodecTest#refusesTypesOutsideTheMessagePackage`; on the stack such a row was parked after 2 min 2 s and its topic got nothing | PASS |
| AC-7 | Every path pattern still matches | Script: 37 patterns match the same files as before, renamed; `reviews.test.mjs` for `config.json` and, new, `rules.json` | PASS |
| AC-8 | Knowledge base checks | `okf-check`, `check-kb-refs`, `docs-check`: 0 errors | PASS |

The live runs of AC-4 to AC-6 were made during implementation; later changes touched only tests, documentation and diagram captions.

## Goal Assessment

Together with SPEC-0179 the project now carries its own name in the code too: no Java package, Gradle group or Avro namespace holds the placeholder.

- **AC-6, exactly:** nothing is published to the row's topic. Like every row that cannot be sent, it is retried for the retry window and then written to
  the dead-letter topic as JSON. The approved design said "parked at once"; that was wrong and is corrected there. No behaviour changed.
- **Scope:** two shared workflow files changed in both sibling repositories, one line each, agreed by the maintainer (D8). They are not committed there.
- **For the maintainer:** a stack that ran before needs the reset in `local-docker-stack.md` once.
- `updated` was set on all renamed pages, so `okf-check` shows 27 drift warnings instead of 219. The rename commit resets them in any case; the pages'
  content was not reviewed for this.

## Policy Review

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | PASS | Schemas change in `oms-contracts` only |
| P-02 | Specification before code, generated models only | PASS | Namespace and package settings change; models generated again |
| P-03 | Never edit generated code | PASS | Generated output was cleaned and rebuilt; `openwiki/` untouched |
| P-04 | Contracts evolve compatibly | EXCEPTION | Declared and approved in the design: every Avro namespace changes once, marked BREAKING, consumers listed. Fields, types and OpenAPI are unchanged (AC-3) |
| P-05 | Every state change is recorded in the event log | N/A | No state change touched |
| P-06 | Kafka only through the transactional outbox | PASS | Relay unchanged; its architecture rule and R04 match the renamed classes |
| P-07 | Schema changes through new Liquibase changesets | N/A | No changelog changed |
| P-08 | Concurrency and idempotency are explicit | N/A | No behaviour change |
| P-09 | Commands and queries stay separate | PASS | Same structure; rule renamed |
| P-10 | State transitions go through the state machine and task pipeline | PASS | Unchanged; rule renamed |
| P-11 | Layering and conventions | PASS | Same layers under `org.omslab.<module>`; policy text follows |
| P-12 | Jackson 3 only | PASS | No import changed but the project's own |
| P-13 | Errors and validation follow the framework specs | N/A | No error answer changed |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | The tests for AC-1 and AC-6 failed before the rename. AC-3 and AC-4 compare two versions, so scripts check them, as the design says |
| P-15 | Observability | PASS | Log levels follow the packages; metrics, dashboards and alerts do not hold the name |
| P-16 | Security | PASS | Security review without a finding; all 15 security paths match the same files as before |
| P-17 | Simplicity and dependencies | PASS | No dependency; build files change in names only |
| P-18 | Modules build standalone | PASS | Each module passed its own check |
| P-19 | Documentation follows behaviour | PASS | 113 pages renamed and dated, a reset section, `log.md` |

## Reviews

| Review | Ran | Findings |
|---|---|---|
| code-review | yes | 3 |
| security-review | yes | 0 |
| acceptance-review | yes | 5 |

| Finding | Source | What | Resolution | Notes |
|---|---|---|---|---|
| F-1 | code-review | `CommandRoutingStructureTest` held the old package as an escaped pattern and so checked nothing | fixed | Pattern renamed; a new test matches it against real class names; the AC-1 test finds escaped forms (it failed on this file and on two diagrams) |
| F-2 | code-review | The reset left a second instance (`oms-core-2`) running with old classes | fixed | `docker compose --profile two-instances down` |
| F-3 | code-review | The reset did not build the jars that the images copy (second round) | fixed | `./gradlew buildAll` first |
| F-4 | acceptance-review | Two workflow files must be identical in the sibling repositories; 14 tests failed | fixed | Agreed by the maintainer, D8; 296 of 296 tests pass |
| F-5 | acceptance-review | The directory tree in `testing.md` showed the old folders | fixed | Tree updated |
| F-6 | acceptance-review | `updated` missing on two pages | fixed | Set |
| F-7 | acceptance-review | No saved output of the live runs | fixed | The figures are in the table above, with the note that the stack is removed |
| F-8 | acceptance-review | AC-6 says nothing is published, but the row goes to the dead-letter topic; the design was corrected after its approval | fixed | Stated in the Goal Assessment and told to the maintainer |

## Automated Evidence

`evidence/last-run.json`: 2026-12-28 13:27 UTC, result **pass**, policy check 0 errors.

| Module | Command | Exit | Time |
|---|---|---|---|
| oms-contracts | `./gradlew check` | 0 | 6 s |
| oms-core | `./gradlew check` | 0 | 9 s |
| oms-streaming-service | `./gradlew check` | 0 | 254 s |
| oms-exchange-simulator | `./gradlew check` | 0 | 136 s |
| oms-price-service | `./gradlew check` | 0 | 7 s |
| oms-kafka-errors | `./gradlew check` | 0 | 9 s |
| oms-ui | `npm --prefix frontend test` | 0 | 50 s |
| oms-ui | `npm --prefix frontend run lint` | 0 | 3 s |
| oms-ui | `./gradlew check` | 0 | 29 s |
| oms-knowledge-base | `node ../tools/okf-check/okf-check.mjs .` | 0 | 2 s |
| oms-knowledge-base | `npm --prefix ../tools/okf-check test` | 0 | 5 s |
| oms-knowledge-base | `node ../tools/okf-check/check-kb-refs.mjs ..` | 0 | 2 s |
| oms-knowledge-base | `node ../tools/docs-check/docs-check.mjs --root ..` | 0 | 2 s |
| oms-knowledge-base | `npm --prefix ../tools/docs-check test` | 0 | 7 s |
| spec-tooling | `node --test` | 0 | 219 s |
| spec-tooling | `node --test ../../tools/spec-hooks/check-hooks.test.mjs` | 0 | 2 s |
| mission-control | `npm run typecheck` | 0 | 13 s |
| mission-control | `npm test` | 0 | 23 s |

The Gradle modules also passed `./gradlew checkAll` from the root. Two earlier runs were cancelled on the laptop when memory ran low, without a failed test; oms-core then passed alone, and the run above reused that result.

The working tree also held changes that do not belong to this ticket: archive moves and other tickets under `specs/`.

## Follow-ups

- The maintainer commits the two changed lines in `developer-cockpit` and `knowledge-server`.
- Before anything is published, or a dependency on `org.omslab` gets a version: register omslab.org and the Maven Central namespace. Until then the composite build resolves these modules locally.
- `openwiki/` follows at its next generated run.
- SPEC-0181 (outlined logo) is waiting for approval of its proposal.

## Verdict

Verdict: GOAL MET
