# Verification — SPEC-0168: Remove Prometheus endpoints, library and test image

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | `/actuator/prometheus` answers 404 in every service | `OperatorAccessIntegrationTest#prometheusEndpointIsGone` (oms-core, default and `query` profile), `SimulatorMetricsIntegrationTest#prometheusEndpointIsGone`, `PriceServiceApiTest#prometheusEndpointIsGone`, `ActuatorEndpointsTest#prometheusEndpointIsGone` (oms-streaming-service, oms-ui) | PASS |
| AC-2 | No Prometheus artifact on a runtime classpath | Gradle task `verifyNoPrometheus`, part of `check` in the five services. It failed in oms-core with the library still present, naming 7 artifacts | PASS |
| AC-3 | `/actuator/metrics` answers 200 for an operator and refuses others | `OperatorAccessIntegrationTest#metricsAndRebuildNeedOps` | PASS |
| AC-4 | The same `oms_*` metrics reach the OTLP endpoint | `OtlpExportIntegrationTest#orderMetricsReachTheEndpoint` (oms-core) | PASS |
| AC-5 | Every alert rule fires past its threshold and stays quiet otherwise, without `prom/prometheus` | `AlertRuleEvaluationTest#rulesFireOnlyWhenTheirThresholdIsCrossed` (72 assertions, 21 rules, on Mimir), `RuleCaseEvaluatorTest`. With the thresholds reversed on purpose, 57 of the 72 assertions failed | PASS |
| AC-6 | The load suite reports the same figures as before | `ActuatorMetricsTest`, `MimirHistogramsTest`, `HistogramSnapshotTest`, `LoadReportWriterTest`, all on recorded or stubbed responses; see the first gap below | PASS |
| AC-7 | An unreachable Mimir stops the load suite with a message naming the URL | `MimirHistogramsTest#unreachableMimirStopsTheRunNamingTheUrl`, `#aMimirThatAnswersAnErrorStopsTheRunToo`, `#anUnusableUrlOrAnswerNamesTheSettingToo` | PASS |

## Goal Assessment

The goal is met for this repository: no service has the endpoint or the library, no test pulls the
`prom/prometheus` image, and the readers of the endpoint use `/actuator/metrics` and Mimir. The cockpit
half is DC-0020 in developer-cockpit.

Not observed:

- **A real load run.** `LoadSuiteRunnerTest` is skipped in every normal test run and was not started: this
  laptop cannot carry it. AC-6 is proven by unit tests only, until the measured run of SPEC-0144.
- **`auth-smoke-test.ps1`.** It was changed but not run, because this machine has no PowerShell.
- **The running containers.** Images built before this change still serve the endpoint until they are rebuilt.

Left on purpose, as scoped in the proposal: Alloy's `prometheus.*` components, Grafana's datasource type and
`/api/prometheus` paths, Mimir's `/prometheus` prefix, `$ObsoleteServices` in `lgtm-smoke-test.ps1`, the spec
archive, assessments and `openwiki/`. Also left: `mission-control/docs/design.md` and
`implementation-plan.md`, old plan documents of a module this ticket does not touch.

## Policy Review

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | no contract is touched |
| P-02 | Specification before code, generated models only | N/A | no API or message change |
| P-03 | Never edit generated code | N/A | generated code is not touched |
| P-04 | Contracts evolve compatibly | N/A | no Avro or OpenAPI change; the removed actuator endpoint is marked BREAKING in the proposal |
| P-05 | Every state change is recorded in the event log | N/A | no order state change |
| P-06 | Kafka only through the transactional outbox | N/A | no publishing change |
| P-07 | Schema changes through new Liquibase changesets | N/A | no schema change |
| P-08 | Concurrency and idempotency are explicit | N/A | no write path change |
| P-09 | Commands and queries stay separate | N/A | no command or query code change |
| P-10 | State transitions go through the state machine and task pipeline | N/A | no transition change |
| P-11 | Layering and conventions | PASS | production code changes are comments only; the new classes are test helpers in the existing `load` and `integration` packages |
| P-12 | Jackson 3 only | PASS | the new helpers parse JSON with `tools.jackson` |
| P-13 | Errors and validation follow the framework specs | N/A | no API error change; refused actuator requests keep their handlers |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | see the table above |
| P-15 | Observability | PASS | metrics keep their names over OTLP (AC-4) and the alert rules stay tested (AC-5) |
| P-16 | Security | PASS | `/actuator/metrics` keeps the `oms-ops` rule (AC-3); no secret is added |
| P-17 | Simplicity and dependencies | PASS | three dependencies and one test image removed, none added; recorded in design.md |
| P-18 | Modules build standalone | PASS | `check` ran in each service's own directory, `verifyNoPrometheus` included |
| P-19 | Documentation follows behaviour | PASS | CLAUDE.md, two READMEs, a diagram and the knowledge-base pages changed; `openwiki/` was not edited |

## Reviews

| Review | Ran | Findings |
|---|---|---|
| code-review | yes | 6 |
| security-review | yes | 0 |
| acceptance-review | yes | 5 |

The code review ran twice: on the whole diff (F-1 to F-3), then on the load package after those fixes
(F-4 to F-6).

| Finding | Source | What | Resolution | Notes |
|---|---|---|---|---|
| F-1 | code-review | The load report was lost when a meter was never registered | fixed | missing figures are now an invalid reason in the report |
| F-2 | code-review | A switched-off export was noticed only after all orders | fixed | the suite looks for its instance in Mimir before the first order |
| F-3 | code-review | Series of other or earlier instances disturbed the counts | fixed | the histograms are read from the one instance under test |
| F-4 | code-review | One failed actuator request after the run still lost the report | fixed | each reading after the run is noted as missing when it fails |
| F-5 | code-review | A passing error ended the wait for Mimir | fixed | it is retried until the deadline; `aReadingThatFailsOnceIsTriedAgain` |
| F-6 | code-review | A gauge without a value (`"NaN"`) might not be read | fixed | it threw; `aGaugeWithoutAValueIsNotANumber` |
| F-7 | acceptance-review | The load report could be lost | fixed | same cause as F-1 |
| F-8 | acceptance-review | Old metric names in the simulator README, its diagram and `event-publication.md` | fixed | they name the meters as Mimir has them |
| F-9 | acceptance-review | The check at the start missed some errors | fixed | `anUnusableUrlOrAnswerNamesTheSettingToo` |
| F-10 | acceptance-review | The evidence was incomplete, with a failed alert rule test | fixed | the failure was the deliberate reversal named under AC-5; the full run below passed |
| F-11 | acceptance-review | Shared files hold lines of other work | fixed | only this ticket's lines are committed |

## Automated Evidence

`evidence/last-run.json`, 2026-12-27 14:37 UTC, result pass. The policy check has no errors.

| Module | Command | Exit | Result |
|---|---|---|---|
| oms-core | `./gradlew check` | 0 | 2,132 tests, 0 failed, 5 skipped (`LoadSuiteRunnerTest` among them); 14:29 UTC |
| oms-streaming-service | `./gradlew check` | 0 | 157 tests, 0 failed; 14:30 UTC |
| oms-exchange-simulator | `./gradlew check` | 0 | 171 tests, 0 failed; 14:30 UTC |
| oms-price-service | `./gradlew check` | 0 | 72 tests, 0 failed; 08:54 UTC |
| oms-ui | `npm --prefix frontend test`, `… run lint`, `./gradlew check` | 0 | 553 frontend tests and 16 Java tests, 0 failed |
| oms-knowledge-base | okf-check, check-kb-refs, docs-check and the tests of the checkers | 0 | pass |

The first four were reused by the last run, because nothing in them had changed since. In oms-core, the streaming service and the
simulator, Gradle in turn took the tests as up to date: the same inputs had been tested in full the same afternoon, between 13:45 and
14:22 UTC. The full runs before that failed for reasons outside this ticket: at 08:56 UTC Docker was not running, and at 14:32 UTC one
frontend test of SPEC-0171 was red while that ticket was being worked on in the same checkout.

## Follow-ups

- Run `oms-core/scripts/auth-smoke-test.ps1` once on a machine with PowerShell.
- The measured load run is SPEC-0144.

## Verdict

Verdict: GOAL MET
