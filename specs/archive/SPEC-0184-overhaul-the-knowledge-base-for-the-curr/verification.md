# Verification — SPEC-0184: Overhaul the knowledge base for the current architecture

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

The tests are in `tools/okf-check/test/` and ran in the last `spec verify` (`evidence/oms-knowledge-base-2.log` and `-5.log`).

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | No reviews or assessments, and a test refuses new ones | `kb-content.test.mjs` "no review or assessment documents", "a review document is found by type, folder or name" | PASS |
| AC-2 | One page for each required topic, linked from its index | `kb-content.test.mjs` "every required topic has one page" (13 pages) | PASS |
| AC-3 | Pages name only classes that exist | `kb-content.test.mjs` "pages name only classes that exist", "an invented class is found in a sample and in prose; planned pages are exempt", "a class that only a comment names does not count as existing" | PASS |
| AC-4 | The debt register holds only open debt, complete entries | `kb-content.test.mjs` "debt register holds only open debt", "an incomplete or resolved debt entry is found", "a badly written debt id and a stale place next to a good one are found" | PASS |
| AC-5 | Every endpoint, command, stream, job and screen belongs to a capability | `kb-coverage.test.mjs` "every feature belongs to a capability", "every command schema belongs to exactly one capability", "mapped paths are read in every form" | PASS |
| AC-6 | Capabilities have requirements and use cases; implemented requirements cite code and tests | `okf-check` rules OMS-CAP, OMS-REQ, OMS-TRACE and OMS-SRC: 276 concepts, 0 errors, 0 warnings | PASS |
| AC-7 | One page of ranked semantic suggestions | `kb-content.test.mjs` "semantic suggestions are complete" (14 suggestions) | PASS |
| AC-8 | All checkers and their tests pass, no reference to a deleted page | `okf-check`, `check-kb-refs`, `docs-check`: 0 findings; 80 and 41 tests pass; `OrderLifecyclePageTest` and `RelayThroughputRecordTest` in the oms-core run | PASS |
| AC-9 | Retrieval evaluation reaches its floors | `RetrievalEvalTest` of knowledge-server on the final pages, 2026-12-29: `Queries: 52   recall@5: 1.000   MRR: 0.897   (floors 0.9 / 0.8)`, BUILD SUCCESSFUL. Keyword search only, no embeddings | PASS |

The run was made in a git worktree at HEAD with only this ticket's files, which is what gets committed.

## Goal Assessment

The goal is met: the reviews are gone, the pages describe the current architecture, the debt register has only open entries, the
catalogue covers everything that the code exposes, every topic that the goal names has a page, and there are ranked suggestions for
the semantic layer.

What a reader should know:
- Every section was reviewed against the code until a new reviewer found no wrong statement (3 to 15 rounds; the counts are in
  `tasks.md`). A stricter, claim-by-claim pass was done only on `infrastructure/observability.md`. It found errors that reviews of
  whole sections had missed, so other pages may still have some.
- The pages were checked by reading code, not on a running stack. The steps to recover the archive replica were derived from the
  code and have never been run; the page says so.
- The search figures flatter: some headings were chosen with the golden queries at hand, and three queries were replaced because
  the pages that answered them are deleted.

## Policy Review

<!-- For each policy: PASS, N/A (with reason) or EXCEPTION (only if the design declared it).
     Answer the policy's review questions against the actual diff
     (`git diff $(git merge-base main HEAD)`), not against the design. -->

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | PASS | No contract is touched or added outside oms-contracts |
| P-02 | Specification before code, generated models only | PASS | No API or schema change; the pages follow the contracts |
| P-03 | Never edit generated code | PASS | No generated file and nothing in `openwiki/` is edited |
| P-04 | Contracts evolve compatibly | N/A | No contract change |
| P-05 | Every state change is recorded in the event log | N/A | Java changes are comments only |
| P-06 | Kafka only through the transactional outbox | N/A | Java changes are comments only |
| P-07 | Schema changes through new Liquibase changesets | PASS | No schema change; applied changelogs are untouched, also where a comment names a moved page |
| P-08 | Concurrency and idempotency are explicit | N/A | No behaviour change; documented in Idempotence and Transactions and Locking |
| P-09 | Commands and queries stay separate | N/A | No behaviour change |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No behaviour change; `OrderLifecyclePageTest` still compares the page with the state machine |
| P-11 | Layering and conventions | PASS | No new classes; the relay reports moved to the test resources of the test that reads them |
| P-12 | Jackson 3 only | N/A | No Java code change |
| P-13 | Errors and validation follow the framework specs | N/A | No behaviour change |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | The new checks were written first and failed first; each AC has a test or a checker rule |
| P-15 | Observability | N/A | No telemetry change; the runbooks were corrected |
| P-16 | Security | PASS | No secrets; TD-34 (commands are not checked for the account) and TD-15 are recorded as open |
| P-17 | Simplicity and dependencies | PASS | No dependency added. `oms-core/build.gradle` loses a test input that is now a test resource (warning R10, decided in design.md) |
| P-18 | Modules build standalone | PASS | Each module builds alone; `RelayThroughputRecordTest` no longer reads the knowledge base |
| P-19 | Documentation follows behaviour | PASS | This ticket is the documentation; `okf-check` and `docs-check` pass |

## Reviews

| Review | Ran | Findings |
|---|---|---|
| code-review | yes | 12 |
| security-review | n/a: no security-relevant path is changed | 0 |
| acceptance-review | yes | 12 |

| Finding | Source | What | Resolution | Notes |
|---|---|---|---|---|
| F-1 | code-review | Tests fail when committed alone, because pages list SPEC-0182 features | rejected | The commit is made from a copy without the SPEC-0182 hunks; all tests pass there |
| F-2 | code-review | Class check misses acronyms, qualified names and paths | fixed | Pattern widened, with a test |
| F-3 | code-review | Malformed debt rows are skipped | fixed | Every table row is an entry, with a test |
| F-4 | code-review | One good place hides a stale one in a debt row | fixed | Every place must exist; TD-29 and TD-30 corrected |
| F-5 | code-review | `check-kb-refs` lost the names of pages deleted without a successor | fixed | List `DELETED`, with a test |
| F-6 | code-review | Second round: a struck-through or badly written debt id is skipped | fixed | See F-3; test extended |
| F-7 | code-review | Second round: `Class.member` and file names are checked only by their first part | fixed | Both parts, or the file, must exist |
| F-8 | code-review | Second round: an archived page counts as current | fixed | The archive folder is skipped again, with a test |
| F-9 | code-review | Second round: index pages are not checked for class names | fixed | Pages without front matter are included |
| F-10 | code-review | Second round: mappings with several or named paths are missed | fixed | `mappedPaths`, with a test; an unreadable path fails |
| F-11 | code-review | Second round: review documents under other names pass | fixed | Pattern widened, fixture extended |
| F-12 | code-review | Second round: a class that only a comment names counts as existing | fixed | Comments and changelogs do not count, with a test |
| F-13 | acceptance-review | AC-5 test ignores endpoints outside the OpenAPI files | fixed | All five Spring services, actuator endpoints and Mission Control are scanned; 17 endpoints added to capabilities |
| F-14 | acceptance-review | A SPEC-0182 line in the price service README | fixed | Not in the commit |
| F-15 | acceptance-review | Three golden queries replaced without a word | fixed | Recorded in tasks.md |
| F-16 | acceptance-review | Known defects missing in the debt register | fixed | TD-37 to TD-42 |
| F-17 | acceptance-review | The log says "belongs to one capability" | fixed | Reworded |
| F-18 | acceptance-review | Conventions say to leave out an empty `features` | fixed | `[]` for none, as the pages do |
| F-19 | acceptance-review | Validation page omits the 404 of a placement | fixed | Added |
| F-20 | acceptance-review | Design is behind the result (NFR-032, NFR-033, TD-34 on) | fixed | Recorded in tasks.md |
| F-21 | acceptance-review | Second round: the stricter register check fails on the commit content | fixed | File names of changelogs count again; 80 of 80 in the copy too |
| F-22 | acceptance-review | Second round: two texts describe the old scope of the feature test | fixed | Reworded |
| F-23 | acceptance-review | Second round: the order query page does not name TD-40 | fixed | Added |
| F-24 | acceptance-review | Second round: the copy held an old `tasks.md` | fixed | The commit takes the ticket folder from the repository |

## Automated Evidence

`evidence/last-run.json`, 2026-12-29 01:42 UTC, result **pass**, all modules run anew (`--all`), policy check without errors:

| Module | Command | Exit | Seconds |
|---|---|---|---|
| oms-knowledge-base | `okf-check`, its tests (80), `check-kb-refs`, `docs-check`, its tests (41) | 0 | 25 |
| oms-core | `./gradlew check`, integration tests included | 0 | 1857 |
| oms-price-service | `./gradlew check` | 0 | 39 |
| oms-streaming-service | `./gradlew check` | 0 | 282 |

The run was made in a git worktree. An earlier run in the shared checkout failed in oms-core on one test,
`DashboardMetricCoverageTest`: the uncommitted code of SPEC-0182 there registers two metrics that have no panel yet. That code is not
part of this ticket.

## Follow-ups

Found while the pages were checked; no ticket exists yet. "Read" means found in the code and not tested.

**Should become tickets first** (severity H in the [debt register](../../../oms-knowledge-base/architecture/technical-debt/technical-debt-register.md))
- TD-34: a command over REST is not checked for the caller's account. TD-25: a replace is not checked against the limits.
- TD-35: a create with an `orderId` that exists blocks its Kafka partition; with an archived one it stops replication (read).
- TD-37, TD-38: quantity of a client order is lost when a market order is closed, or ends with a replace pending (read).
- TD-39: a cancel after an unanswered replace can hold the order tree (read).

**Also in the register:** TD-36 (registry outage dead-letters valid commands), TD-40 (mistyped filter returns every order), TD-41
(blotter looks live without Kafka), TD-42 (retention by order).

**Alerts and dashboards**
- p95 panels of timers without histogram buckets show no value.
- The panel "Leadership held" is red at the normal value and hides a second holder.
- Texts in `oms-rules.yml` contradict the runbooks: `oms-leadership`, `oms-replication-lag`, `oms-dead-letters`,
  `oms-database-pool-timeouts`, `oms-commands-failed`, and the header on thresholds.
- `kafka.dead.letters.failed` is never counted for the Spring listeners. A failed end-of-day run has no metric.
- `streaming_order_events_dropped` is on no dashboard, and `DashboardMetricCoverageTest` cannot see it.

**Build, scripts and texts**
- `CLAUDE.md`: `buildAll` does need Docker (streaming and simulator tests), and `docker compose up -d --build <service>` ships the old
  jar unless `bootJar` ran first.
- `lgtm-smoke-test.ps1` calls `powershell`, so on Linux one check can pass without having run.
- `docker-compose.yml`, `mimir-config.yml` and `observability.md` are no declared inputs of the oms-core tests that read them.
- `verifyContracts` does not scan oms-price-service. CI does not run the tests of `tools/okf-check`.
- Several Javadoc comments say `FOR UPDATE` where Hibernate sends `FOR NO KEY UPDATE`.

**To try on a running stack:** the recovery of the archive replica after an invalidated slot.

**Knowledge server:** the ranked list is in
[Semantic Suggestions](../../../oms-knowledge-base/semantic-layer/semantic-suggestions.md). It also reports a search as "hybrid" when the
model failed for the query.

## Verdict

Verdict: GOAL MET
