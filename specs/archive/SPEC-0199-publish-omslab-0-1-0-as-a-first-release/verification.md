# Verification — SPEC-0199: Publish OMSLab 0.1.0 as a first release

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

Tests in `release-check.test.mjs` ran in this verify run: evidence/spec-tooling-4.log, 10 of 10 passed. "Recorded run" means a run
outside `spec verify` on 2027-01-01, as the design declares (D5, D6).

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | Seven modules report 0.1.0 | "the modules of this repository have one version". Recorded run: `./gradlew :<module>:properties --property version` printed `version: 0.1.0` seven times | PASS |
| AC-2 | A differing version is reported | "a module with another version is reported": exit 1, exact message with module and both versions; also a module without a version, and no modules at all | PASS |
| AC-3 | A release needs a changelog entry | "a release version needs a changelog entry": five texts without a valid entry fail, `-SNAPSHOT` without an entry passes | PASS |
| AC-4 | Changelog entry for 0.1.0 | "the changelog describes 0.1.0", "a changelog entry has no relative link" | PASS |
| AC-5 | README status note | "the README says what OMSLab is not": before the overview, three phrases | PASS |
| AC-6 | The quick start builds all images from a fresh clone | "the quick start builds the jars before the stack". Recorded run in a clone without any jar: `./gradlew bootJarAll` exit 0 (83 s), `docker compose build` of the five services exit 0 (199 s). Only the clone was fresh: Gradle's and Docker's caches were those of this machine | PASS |
| AC-7 | An old jar does no harm | "every image copies the jar that bootJar writes". Recorded run with a `0.0.1-SNAPSHOT` jar in all five `build/libs`: exit 0, and the manifest in each image says `Implementation-Version: 0.1.0` | PASS |
| AC-8 | The check runs on every push | `ci-workflow.test.mjs`: "the release check runs on every push" and "every verify command runs in CI" (evidence/spec-tooling-1.log) | PASS |

## Goal Assessment

The goal asks for a first release with release notes and a README status note that says what OMSLab is
and is not. The release notes and the status note are written, and the repository can be released: one
version, images that build for it, a quick start that works from a clone, and a check in CI.

**v0.1.0 is not published yet.** The goal names the tag. The approved proposal puts the tag and the
GitHub release after the push and a green CI, because they publish the commit of this ticket. The steps
are in `oms-knowledge-base/delivery/ci-cd.md`, "Making a release".

The proposal's Impact table names the jars `*-0.1.0.jar`; the approved design replaced that with
`application.jar` (F-10). The recorded runs were made before the review fixes. Those changed only
documents and one test, no build file or Dockerfile.

## Policy Review

<!-- For each policy: PASS, N/A (with reason) or EXCEPTION (only if the design declared it).
     Answer the policy's review questions against the actual diff
     (`git diff $(git merge-base main HEAD)`), not against the design. -->

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No contract is touched |
| P-02 | Specification before code, generated models only | N/A | No API or message change |
| P-03 | Never edit generated code | PASS | Nothing under `build/generated*` is edited |
| P-04 | Contracts evolve compatibly | N/A | The contracts do not change |
| P-05 | Every state change is recorded in the event log | N/A | No state change |
| P-06 | Kafka only through the transactional outbox | N/A | No messaging change |
| P-07 | Schema changes through new Liquibase changesets | N/A | No schema change |
| P-08 | Concurrency and idempotency are explicit | N/A | No command or update path changes |
| P-09 | Commands and queries stay separate | N/A | No application code changes |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No transition changes |
| P-11 | Layering and conventions | PASS | The tool has the shape of `tools/ci-status`: one CLI file, one test file |
| P-12 | Jackson 3 only | N/A | No Java code changes |
| P-13 | Errors and validation follow the framework specs | N/A | No API changes |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Each test was seen failing first; AC-1, AC-6 and AC-7 also have a recorded run (design D5, D6) |
| P-15 | Observability | N/A | No new flow |
| P-16 | Security | PASS | No secrets; README and changelog name the development passwords and plain connections as limits |
| P-17 | Simplicity and dependencies | PASS | No new dependency. The R10 warnings are the version lines and the fixed jar name, recorded as D1 and D2 |
| P-18 | Modules build standalone | PASS | Each module keeps its own version line; `spec verify` runs every module |
| P-19 | Documentation follows behaviour | PASS | `ci-cd.md`, `local-docker-stack.md`, `service-template.md` and `log.md` are updated |

## Reviews

| Review | Ran | Findings |
|---|---|---|
| code-review | yes | 2 |
| security-review | n/a: `spec step` printed "not required: no security-relevant path is changed" | 0 |
| acceptance-review | yes (two rounds, verdict MET in both) | 10 |

| Finding | Source | What | Resolution | Notes |
|---|---|---|---|---|
| F-1 | code-review | The relative link in the changelog entry breaks in the GitHub release text | fixed | Link removed; new test "a changelog entry has no relative link" |
| F-2 | code-review | The documented `git tag` names no commit and could tag another session's commit | fixed | The steps keep the release commit and use it for CI, tag and notes |
| F-3 | acceptance-review | Changelog: "entitlements on every read" is too strong, and the missing account check of REST commands (TD-34) is not listed | fixed | Both corrected, the phrase also in the README |
| F-4 | acceptance-review | Changelog: pre-trade limits and replay read as more complete than they are (TD-25) | fixed | Limits on create only; replay only in code |
| F-5 | acceptance-review | `ci-cd.md` says that an old jar never ends up in an image | fixed | It now says that without a new `bootJar` the last build is used |
| F-6 | acceptance-review | Single-service rebuilds in three READMEs omit `bootJar` | fixed | Line added in each |
| F-7 | acceptance-review | Three pages start the stack without building the jars | fixed | Corrected; module `mission-control` added to the ticket |
| F-8 | acceptance-review | Changelog does not say that the ports listen on all interfaces | fixed | Added to the known limits |
| F-9 | acceptance-review | Quotes are missing from the "not built" list | fixed | Added |
| F-10 | acceptance-review | The proposal's Impact table says that jars are named `*-0.1.0.jar` | rejected | The approved design (D1) replaced this with `application.jar`; no AC names the jar |
| F-11 | acceptance-review | Second round: design and tasks do not mention the added pages and module | fixed | Recorded in design.md and in the Notes of tasks.md |
| F-12 | acceptance-review | Second round: "no endpoint for it" could be read as no endpoint for the events | fixed | Reworded |

## Automated Evidence

`evidence/last-run.json`, 2027-01-01 10:47 UTC: **pass**. Policy check: no errors; seven R10 warnings for
the `build.gradle` changes, covered by D1 and D2.

| Module | Result |
|---|---|
| oms-contracts, oms-kafka-errors, oms-core, oms-streaming-service, oms-exchange-simulator, oms-price-service | `./gradlew check` exit 0. In oms-core the integration tests were up to date for Gradle and not run again |
| oms-ui, mission-control, oms-knowledge-base | all commands exit 0 |
| stack | `npm run verify:stack` exit 0: 7 scenarios passed on images built with the new Dockerfiles |
| spec-tooling | 4 commands exit 0: 342 tests passed, none skipped |

The first run failed in one spec-tooling test, `queue.test.mjs` "a run whose ticket has left during the
wait stops" (SPEC-0158). This ticket does not touch that code. The test passed 6 of 6 times alone and in
the second run, which reused the other modules' results. The cause is in Follow-ups.

## Follow-ups

- Tag `v0.1.0`, create the GitHub release, then set `0.2.0-SNAPSHOT`.
- `spec.mjs`, `queueForVerify`: if a ticket's folder is moved just before the progress file is written,
  `writeProgress` creates the folder again. Seen in the first verify run; proposed as a task of its own.
- The local stack publishes nearly all ports on every network interface. Binding them to localhost would
  be safer for people who try the release.
- TD-25 and TD-34 (limits on replace, account check of REST commands) are now public known limits.

## Verdict

Verdict: GOAL MET
