# Design — SPEC-0140: Alert on measured conditions that raise none

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

- **The rules** are in `oms-core/grafana/provisioning/alerting/oms-rules.yml`: one group in the
  OMS folder, evaluated every 30 s, 13 rules. Each rule has a Mimir query `A` (instant), a
  threshold expression `C`, `for`, `noDataState`, `execErrState: Error`, a `severity` label and
  the annotations `summary`, `description`, `runbook_url`, `__dashboardUid__` and `__panelId__`.
  The notification policy routes every rule of the folder to the `oms-webhook` contact point.
- **Counters arrive in Mimir without `_total`** (the services push over OTLP). The existing rules
  read a counter's rise as `X - (X offset W or X * 0)`, which also counts a series that first
  appears at 1; `increase()` would miss that first event. `oms-dead-letters` and
  `oms-unknown-venue` are written this way.
- **The meters the new rules read exist today:**
  - `oms_commands_consumed{type, outcome}`, counted by `CommandListener` per attempt;
  - `oms_command_log_write_failures`, counted by `CommandLogWriter`;
  - `oms_outbox_pending`, a gauge of `OutboxRelay`;
  - `oms_end_of_day_failures{step, venue}`;
  - `hikaricp_connections_timeout{pool}`, the connection pool's own counter;
  - `kafka_dead_letters{service_name, topic, side, exception}` from oms-kafka-errors, where
    `exception` is the simple class name of the root cause. A refused venue fact that is kept for
    an operator (SPEC-0135) is a dead letter with `exception="VenueFactRefusedException"`.
- **The tests that guard the rules** (oms-core, `src/test/java/org/example/oms/integration/`):
  - `AlertRuleEvaluationTest#rulesFireOnlyWhenTheirThresholdIsCrossed` converts the rule file to
    Prometheus rules (alert name = the uid with `_` for `-`) and runs `promtool test rules` on
    `src/test/resources/alerting/rule-tests.yml`;
  - `AlertRulesProvisioningTest`: `RULE_UIDS` lists the expected rules;
    `everyRuleQueriesAKnownMetric` checks each queried metric against `KnownMeters.ofStack`;
    `everyRuleCarriesItsAnnotationsAndLinksAnExistingPanel` checks the annotations, that
    `runbook_url` ends in `#<uid>`, and that the linked dashboard panel exists;
    `everyRuleUsesMimirAndIsRoutedToTheContactPoint`;
  - `AlertingProvisioningContainerTest` loads the file into a real Grafana.
- **Runbooks** are `### <uid>` sections under "Runbooks" in
  `oms-knowledge-base/infrastructure/observability.md`, which also has the alert list and the
  section "Database waits: lock, statement and pool timeouts".
- The command consumer's group is `orders-group` on the topic `commands` (`application.yml`).

Closest example: the rules `oms-unknown-venue` and `oms-pretrade-config-refusals` (SPEC-0103,
SPEC-0104) with their rule tests and runbook sections.

## Approach

Seven rules are appended to the group, each a sibling of the existing ones: same data source,
same structure, `noDataState: OK`, `execErrState: Error`. `SEL` stands for the selector that is
repeated inside one expression.

| uid | Query A | Condition | for | Severity | Panel |
|---|---|---|---|---|---|
| `oms-commands-failed` | `sum by (type) (SEL - (SEL offset 5m or SEL * 0))` with `SEL = oms_commands_consumed{service_name="oms-core", outcome="failed"}` | `> 10` | 0s | warning | `oms-overview` 5 |
| `oms-commands-refused` | the same with `outcome="refused"` and `offset 10m` | `> 20` | 0s | warning | `oms-overview` 5 |
| `oms-command-log-write-failures` | `sum(SEL - (SEL offset 5m or SEL * 0))` with `SEL = oms_command_log_write_failures{service_name="oms-core"}` | `> 0` | 0s | critical | `oms-overview` 14 |
| `oms-outbox-backlog-size` | `max(oms_outbox_pending{service_name="oms-core"})` | `> 1000` | 5m | warning | `oms-overview` 111 |
| `oms-end-of-day-failures` | `sum by (step, venue) (SEL - (SEL offset 15m or SEL * 0))` with `SEL = oms_end_of_day_failures{service_name="oms-core"}` | `> 0` | 0s | critical | `oms-overview` 10 |
| `oms-database-pool-timeouts` | `sum by (pool) (SEL - (SEL offset 5m or SEL * 0))` with `SEL = hikaricp_connections_timeout{service_name="oms-core"}` | `> 0` | 0s | critical | `oms-pipeline` 24 |
| `oms-venue-fact-refused` | `sum by (topic) (SEL - (SEL offset 5m or SEL * 0))` with `SEL = kafka_dead_letters{service_name="oms-core", exception="VenueFactRefusedException"}` | `> 0` | 0s | critical | `oms-pipeline` 21 |

- **The table shows the first form of the count expressions.** The final ones clamp each series'
  rise at 0, see D7.
- **Rise, not rate.** The thresholds of the proposal are counts in a window, so each rule reads
  the rise of the counter over its window. A restart resets the counter; the difference is then
  negative and the rule stays quiet for one window.
- **Several instances.** Each instance pushes its own series; `sum by (…)` adds them, so the
  threshold is for the service. `oms-outbox-backlog-size` takes the `max`, as the two existing
  outbox rules do: every instance reports the same table.
- **An absent series** gives no data, and `noDataState: OK` keeps the rule quiet (AC-6).
- **Summaries** name the count and the labels, for example
  `{{ $values.A }} failed {{ $labels.type }} attempt(s) in the last 5 min`. Descriptions say what
  the condition means and name the first thing to look at.
- **Runbooks.** Seven `### <uid>` sections in observability.md, after `oms-database-down`:
  - `oms-commands-failed`: find the type's failures in the command log
    (`GET /api/query/orders/{orderId}/commands`, outcome FAILED) and the ERROR lines; a
    concurrency failure points to "Database waits"; a record that keeps failing ends on the
    dead-letter topic (`oms-dead-letters`).
  - `oms-commands-refused`: the refusal reasons in the command log; repeats are normal in small
    numbers; a producer that sends commands the state refuses is the usual cause.
  - `oms-command-log-write-failures`: the audit record of a refused or failed command is missing;
    the ERROR line of `CommandLogWriter` names the command; check the database first.
  - `oms-outbox-backlog-size`: the relay is behind; check `oms-outbox-stuck`, the broker, the
    relay's leadership and the publish time.
  - `oms-end-of-day-failures`: the step and venue; the job retries on its next run; the orders
    that stay open are listed with the query the section gives.
  - `oms-database-pool-timeouts`: links to "Database waits" for the pool; a held lock or a slow
    statement is the usual cause.
  - `oms-venue-fact-refused`: the operator procedure of SPEC-0135: list every refused fact on the
    dead-letter topic, decide for each, redrive or record. The alert names the topic, not the
    order, and stays one alert while more facts arrive.
- **The alert list** in observability.md and the Alerts bullet in CLAUDE.md name the new rules.
- **`RULE_UIDS`** in `AlertRulesProvisioningTest` gains the seven uids.

Mapping of the proposal's What Changes: the seven rules → the table; runbook sections → above;
rule tests → Test Strategy; the test of `oms-kafka-consumer-lag` → Test Strategy AC-8; the alert
list → above.

## Contract Changes

None — no API or schema changes.

## Data & Persistence

None — the rules are provisioned from a file; Grafana stores them itself. No rule is removed, so
`deleteRules` is unchanged.

## Events & Messaging

None — no events, messages or topics change. Notifications use the existing contact point and
policy.

## Domain, State & Orchestration

None — no application code changes.

## Alternatives & Decisions

- **D1 — The rise as `X - (X offset W or X * 0)`.** Alternative: `increase(X[W])`. Rejected: a
  labelled counter is created at its first event with the value 1, and `increase` of a series
  that starts at 1 is 0. For "any failure" rules that first event is the one that matters. The
  existing rules made the same choice.
- **D2 — `for: 0s` on the count rules.** The window is in the query, so a `for` would add a delay
  without adding evidence. Only the backlog gauge has a `for`, which is how the proposal states it.
- **D3 — Sum over instances.** Alternative: a threshold per instance. Rejected: the proposal's
  thresholds are for the OMS, and with two instances a command that keeps failing is retried on
  whichever owns the partition.
- **D4 — `oms-venue-fact-refused` is labelled by topic only** (the proposal's deferred question).
- **D5 — Every rule links an existing dashboard panel.** The provisioning test requires a panel.
  No panel is added: the commands, command-log, outbox, end-of-day, pool and dead-letter panels
  exist.
- **D6 — No new meter and no application change.** If a rule cannot be written on today's meters,
  that is a finding for the ticket, not something to patch here. All seven can.
- **D7 — The rise is clamped at 0 per series** (added after the independent review):
  `sum(clamp_min(X - (X offset W or X * 0), 0))`. Without it, one instance whose counter restarts
  gives a negative rise that cancels a failure on the other instance in the sum. The three existing
  rules of this form are not changed here.
- No new dependency and no build change.

## Risks & Mitigations

| Risk | Mitigation |
|---|---|
| A provisional threshold is noisy in the development stack (a load run refuses many commands on purpose) | Thresholds are per type and window; the runbook says so, and the values are one number each in the rule file. `oms-commands-refused` is a warning |
| The count rules resolve after their window although the cause remains | Stated in each runbook: the notification is the signal; the command log and the dead-letter topic hold the facts |
| A redelivered record raises `failed` once per attempt | That is why the failed rule needs more than 10 in 5 minutes (the proposal's resolved question); the backoff of a retried record stays below that |
| A rule reads a series name that no service reports | `everyRuleQueriesAKnownMetric` (AC-10) |
| A runbook anchor does not match its uid | `everyRuleCarriesItsAnnotationsAndLinksAnExistingPanel`, and the new anchor check of AC-9 |
| The file does not load into Grafana | `AlertingProvisioningContainerTest` |

## Test Strategy

Rule tests are cases in `oms-core/src/test/resources/alerting/rule-tests.yml`, run by
`AlertRuleEvaluationTest#rulesFireOnlyWhenTheirThresholdIsCrossed`
(`./gradlew integrationTest --tests 'org.example.oms.integration.AlertRuleEvaluationTest'`). The
cases are written first and fail until the rule exists. Series are sampled every 15 s.

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | integration (promtool) | `rule-tests.yml`: `11 failed attempts of one type in 5 min fire`, `10 failed attempts stay quiet` | `oms_commands_failed` fires with `type` and `severity: warning` at a rise of 11, not at 10; a second type below the threshold does not fire |
| AC-2 | integration (promtool) | `rule-tests.yml`: `21 refusals of one type in 10 min fire`, `20 refusals stay quiet`, `applied commands stay quiet` | `oms_commands_refused` fires with `type` at 21; not at 20; not for `outcome="applied"` |
| AC-3 | integration (promtool) | `rule-tests.yml`: `one command-log write failure fires and resolves after 5 min`, `a flat counter stays quiet` | `oms_command_log_write_failures` is critical after a rise of 1, and has no alert 6 minutes after the last rise |
| AC-4 | integration (promtool) | `rule-tests.yml`: `1,001 pending rows for 5 min fire`, `1,001 for 2 min stay quiet`, `1,000 for 5 min stay quiet` | `oms_outbox_backlog_size` |
| AC-5 | integration (promtool) | `rule-tests.yml`: `an end-of-day failure fires with step and venue` | `exp_labels` has `step` and `venue`; a second venue without a rise has no alert |
| AC-6 | integration (promtool) | `rule-tests.yml`: `a pool timeout fires`, `an absent pool counter stays quiet` | Fires at a rise of 1; with the series missing (`_`) there is no alert |
| AC-7 | integration (promtool) | `rule-tests.yml`: `a refused venue fact fires with its topic`, `a dead letter with another exception stays quiet` | `oms_venue_fact_refused` has the `topic` label; `exception="IllegalStateException"` does not fire it (and does fire `oms_dead_letters`) |
| AC-8 | integration (promtool) | `rule-tests.yml`: `the command consumer's lag fires` | `kafka_consumergroup_lag{consumergroup="orders-group", topic="commands"}` above 1,000 for 5 minutes fires `oms_kafka_consumer_lag` with that group |
| AC-9 | integration | `AlertRulesProvisioningTest#everyRuleCarriesItsAnnotationsAndLinksAnExistingPanel` (existing, `RULE_UIDS` extended); `#everyRunbookUrlPointsToAHeadingOfObservability` (new); `AlertingProvisioningContainerTest#rulesAreProvisionedReadOnlyInFolderOms` (existing) | Every rule has its annotations; each `runbook_url` anchor is a `### <uid>` heading in observability.md; all 20 rules load into Grafana |
| AC-10 | integration | `AlertRulesProvisioningTest#everyRuleQueriesAKnownMetric` (existing) | No metric of the rule file is unknown to `KnownMeters.ofStack` |

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No contract involved |
| P-02 | Specification before code, generated models only | n/a | No API or model changes |
| P-03 | Never edit generated code | n/a | No generated code touched |
| P-04 | Contracts evolve compatibly | n/a | No contract changes |
| P-05 | Every state change is recorded in the event log | n/a | No application code |
| P-06 | Kafka only through the transactional outbox | n/a | No messaging |
| P-07 | Schema changes through new Liquibase changesets | n/a | No schema change |
| P-08 | Concurrency and idempotency are explicit | n/a | No application code |
| P-09 | Commands and queries stay separate | n/a | No API changes |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No transition involved |
| P-11 | Layering and conventions | comply | The rules follow the structure, labels and annotations of the existing ones in the same file |
| P-12 | Jackson 3 only | n/a | The one new test method reads YAML and Markdown as the existing ones do |
| P-13 | Errors and validation follow the framework specs | n/a | No error path changes |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Each rule has a firing and a quiet case in `rule-tests.yml`, written before the rule |
| P-15 | Observability | comply | This is the change: seven measured conditions get an alert and a runbook; no meter is renamed |
| P-16 | Security | n/a | No secret; the contact point is unchanged |
| P-17 | Simplicity and dependencies | comply | No new meter, panel, dependency or tool |
| P-18 | Modules build standalone | comply | Only files of oms-core and the knowledge base change |
| P-19 | Documentation follows behaviour | comply | The runbooks and the alert list are part of the change |

## Knowledge Base Updates

- `oms-knowledge-base/infrastructure/observability.md` — the alert list, seven runbook sections,
  and the series names without `_total` where the page names these counters.
- `CLAUDE.md` — the Alerts bullet under Monitoring names the new conditions.
- `oms-knowledge-base/log.md` — R-15 closed.
