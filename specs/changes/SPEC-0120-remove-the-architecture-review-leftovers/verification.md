# Verification — SPEC-0120: Remove the architecture review leftovers (TD-17)

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | oms-contracts `check` fails on `useSpringBoot3`, on a spring generator without `useSpringBoot4`, or on `buildDir`; passes here | `verifyBuildHygiene` run before the fixes failed with 12 findings: `useSpringBoot3` and missing `useSpringBoot4` in oms-contracts, oms-core, oms-price-service and oms-ui; `buildDir` in oms-core and oms-ui; the two test files. After the fixes, oms-contracts `./gradlew check` exits 0 (evidence/oms-contracts-1.log) | PASS |
| AC-2 | The four modules pass `check` with `useSpringBoot4`, and the generated sources equal the Boot 3 ones apart from `@Generated` | `check` exit 0 in oms-contracts, oms-core (integration tests included, 1067 s), oms-price-service and oms-ui (`npm test` and Gradle `check`) (evidence/*-1.log, oms-ui-2.log). Before/after regeneration: `diff -rq -I '@Generated(value'` gives 0 differing files: oms-contracts 63, oms-core 6, oms-price-service 1 and oms-ui 1 generated files | PASS |
| AC-3 | The check fails on `test.*` under `src/main/resources`; the two files are gone | Same red run: `oms-core/src/main/resources/test.txt` and `oms-streaming-service/src/main/resources/static/test.html` were reported. Both were removed with `git rm`, and the check now passes | PASS |
| AC-4 | `GET /test.html` → 404 | `StaticTestPageGoneTest#testHtmlIsNotServed`: red before the deletion (200 OK), green after; in oms-streaming-service `check` (evidence/oms-streaming-service-1.log) | PASS |
| AC-5 | TD-17 resolved in the register, okf-check 0 errors | The register has no `| TD-17 |` row (`grep -c` = 0), and its "Resolved since the reviews" names TD-17 and SPEC-0120. `okf-check`: 208 concepts, 0 errors | PASS |

## Goal Assessment

Met. TD-17 named four leftovers, and each is gone:
- **The generator** targets Spring Boot 4 in all four modules that run it. A regeneration before and
  after the switch showed identical sources apart from the `@Generated` line, so the goal's "or
  record why Boot 3 output is right" did not arise.
- **The two test files** are deleted, and `/test.html` answers 404.
- **`buildDir`** is replaced by `layout.buildDirectory` in oms-core (the goal names it) and in
  oms-ui, which had the same leftover.
- **TD-17** is marked resolved in the register.

Beyond the goal, `verifyBuildHygiene` keeps the leftovers from coming back.

Left out on purpose: `useJackson3` and a generator upgrade (proposal, Out of scope).

## Policy Review

<!-- For each policy: PASS, N/A (with reason) or EXCEPTION (only if the design declared it).
     Answer the policy's review questions against the actual diff
     (`git diff $(git merge-base main HEAD)`), not against the design. -->

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | PASS | No contract moved; the generator options changed in place. `verifyContracts` still runs in `check` |
| P-02 | Specification before code, generated models only | PASS | The models and interfaces are still generated from the same specs |
| P-03 | Never edit generated code | PASS | Only generator options changed. No file under `build/generated` was edited by hand; the build regenerated them |
| P-04 | Contracts evolve compatibly | PASS | No spec change, and `diff -rq -I '@Generated(value'` between the Boot 3 and Boot 4 generations gives 0 differing files in all four modules |
| P-05 | Every state change is recorded in the event log | N/A | No order state touched |
| P-06 | Kafka only through the transactional outbox | N/A | No messaging change |
| P-07 | Schema changes through new Liquibase changesets | N/A | No database change |
| P-08 | Concurrency and idempotency are explicit | N/A | No runtime path changed |
| P-09 | Commands and queries stay separate | N/A | The same interfaces are generated |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No transition changed |
| P-11 | Layering and conventions | PASS | `layout.buildDirectory` used the way the other modules already did; `verifyBuildHygiene` follows `verifyContracts` |
| P-12 | Jackson 3 only | N/A | No Jackson code touched |
| P-13 | Errors and validation follow the framework specs | N/A | No error path changed |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | `verifyBuildHygiene` ran red first, listing all 12 findings, then green. `StaticTestPageGoneTest` ran red (200 instead of 404) before the deletion |
| P-15 | Observability | N/A | No telemetry change |
| P-16 | Security | PASS | A page that loaded scripts from unpkg and was served without authentication is gone |
| P-17 | Simplicity and dependencies | PASS | No new dependency. Build changes are the generator option, the `buildDir` replacements and one verification task, all recorded in design.md |
| P-18 | Modules build standalone | PASS | Each module still builds alone. `verifyBuildHygiene` scans only the sibling directories that exist, like `verifyContracts` |
| P-19 | Documentation follows behaviour | PASS | The register resolves TD-17 and log.md has an entry |

## Independent Review

The spec-reviewer agent returned **MET**. It found every AC proven, every policy PASS or N/A, and
no goal gap. It also checked the Boot 4 equivalence independently, in the generator's bytecode and
templates:
- `useSpringBoot4` turns off `useSpringBoot3` and turns on the same `useJakartaEe`, Jakarta package
  and springdoc mappings.
- Only `pom-sb3/sb4.mustache` and `libraries/spring-boot/application.mustache` tell the two apart.
  Neither is generated here, because `globalProperties` limits each task to `apis` or `models`.
- The generated sources still import `jakarta.validation` and `jakarta.annotation.Generated`, and
  nothing from `javax`.

It reported six minor findings:
1. **The generator check is per file, not per task.** A file with one Boot 4 task and one without
   would pass. Not changed: it matches AC-1's wording, and every file today uses a single options
   map.
2. **The patterns missed other spellings.** They missed `generatorName.set("spring")`,
   `getBuildDir()` and `build.gradle.kts` files. Fixed: the check reads `build.gradle` and
   `build.gradle.kts`, and matches `generatorName.set(...)` and `(get)?[bB]uildDir`. A throwaway
   probe module with `generatorName.set("spring")`, `project.getBuildDir()` in
   `build.gradle.kts`, and `src/main/resources/test.json` was reported on all three counts, then
   deleted.
3. **A comment that mentions `buildDir` fails the check.** Accepted in the design (Risks &
   Mitigations); the message names the file.
4. **AC-3 covers only top-level module folders and the exact `test.*` name.** That is the AC's
   wording, and it covers every JVM module.
5. **verification.md was unfilled, and the Boot 3/Boot 4 diff is not in `evidence/`.** Filled in
   now. The diff command and its result are recorded in the AC-2 row, backed by the reviewer's
   generator analysis above. The red runs of T-1 and T-2 are recorded in the AC rows; agents
   cannot write `evidence/`.
6. **The register's `sources` did not list `oms-contracts/build.gradle`.** Fixed, so OMS-DRIFT
   notices when `verifyBuildHygiene` changes.

After the fixes, `spec verify` was re-run (see Automated Evidence).

## Automated Evidence

`evidence/last-run.json`: ran 2026-12-11T12:19:45Z (after the review fixes), result pass, fingerprint 630c23f65e7d30c5. The first run, at 2026-12-11T12:14:31Z, executed every task. In the re-run, Gradle found oms-core and oms-streaming-service up to date, so their 4 s and 3 s `check`s reuse that run's results, with the same inputs. The times below are from the first run.
- Policy check (changes since main): PASS, no errors, 5 warnings. All five are R10 P-17 build changes:
  `docker-compose.yml` (SPEC-0119's change, answered in that ticket's design) and the four
  `build.gradle` files (answered in this design → Alternatives & Decisions).
- Commands, each exit 0:

| Module | Command | Time |
|---|---|---|
| oms-contracts | `./gradlew check` | 2 s |
| oms-core | `./gradlew check` | 1067 s |
| oms-streaming-service | `./gradlew check` | 101 s |
| oms-exchange-simulator | `./gradlew check` | 3 s |
| oms-price-service | `./gradlew check` | 3 s |
| oms-ui | `npm test` | 24 s |
| oms-ui | Gradle `check` | 19 s |

Also run: `./gradlew compileJava --warning-mode all` in oms-core printed no deprecation; oms-ui's
`copyReactBuild` built the frontend into `build/resources/main/static` with the new paths;
`node tools/docs-check/docs-check.mjs` reported 0 errors.

## Follow-ups

- `useJackson3` stays off. Revisit it with the next generator upgrade, together with Lombok's
  `@Jacksonized` on the models.
- `verifyBuildHygiene` checks generator options per file. If a build file ever gets a second
  spring task with its own options map, make the check per task.

## Verdict

Verdict: GOAL MET
