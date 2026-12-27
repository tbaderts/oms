# Proposal — SPEC-0140: Alert on measured conditions that raise none

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

oms-core measures several conditions an operator must act on, and no alert rule reads them. This is
finding R-15 of the
[architecture review](../../../oms-knowledge-base/architecture/assessments/architecture-review-2026-12-16.md).
An operator learns of them only by looking at a dashboard at the right moment.

Thirteen rules are provisioned today (`oms-core/grafana/provisioning/alerting/oms-rules.yml`). None
of them covers:

- **Commands that are refused or fail.** `oms.commands.consumed{type,outcome}` counts every Kafka
  command as applied, refused or failed. A burst of failures is visible only as retries in the log.
- **A command-log row that could not be written.** `oms.command_log.write_failures` counts a gap in
  the audit trail. `CommandLogWriter` counts and swallows the failure by design.
- **A growing outbox backlog.** `oms.outbox.pending` is a gauge; only the age of the oldest row
  alerts (`oms-outbox-backlog-age`).
- **End-of-day failures.** `oms.end-of-day.failures{step,venue}` counts orders the close or expiry
  step could not process. They stay open overnight.
- **Database pool timeouts** (noted from SPEC-0136). `hikaricp_connections_timeout` rises when
  a command could not get a connection within the limit. The runbook section "Database waits"
  exists, but nothing points an operator to it.
- **A refused venue fact** (noted from SPEC-0135). `oms-dead-letters` sums by service and topic, so
  its notification cannot say that a dead letter is a fill or an accept the rules refused. That
  case needs an operator to apply or book the fact, and it deserves its own name.

The consumer falling behind, which the Goal lists, got its rule in the meantime:
`oms-kafka-consumer-lag` (SPEC-0133) watches every consumer group, the command consumer included.

If nothing is done, these conditions are found late or not at all.

## What Changes

Seven alert rules are added to the OMS folder. Thresholds are provisional, like those of
`oms-sla-latency`, until production data exists.

| Rule | Fires when | Severity |
|---|---|---|
| `oms-commands-failed` | more than 10 failed command attempts of one type within 5 minutes | warning |
| `oms-commands-refused` | more than 20 refused commands of one type within 10 minutes | warning |
| `oms-command-log-write-failures` | any command-log write failure within 5 minutes | critical |
| `oms-outbox-backlog-size` | more than 1,000 pending outbox rows for 5 minutes | warning |
| `oms-end-of-day-failures` | any end-of-day failure within 15 minutes, by step and venue | critical |
| `oms-database-pool-timeouts` | any connection-pool timeout within 5 minutes | critical |
| `oms-venue-fact-refused` | any new dead letter whose exception is `VenueFactRefusedException` | critical |

- Each rule has a runbook section in
  [observability.md](../../../oms-knowledge-base/infrastructure/observability.md) and names it in
  its `runbook_url`.
- Each rule has rule tests in `rule-tests.yml`: one where it fires and one where it stays quiet.
- `oms-kafka-consumer-lag` gets a rule test with the command consumer's group, to prove that the
  existing rule covers the Goal's "consumer falling behind".
- The alert list in observability.md and in CLAUDE.md names the new rules.

## Scope

### In scope

- The seven rules above, their rule tests and runbook sections.
- A rule test of `oms-kafka-consumer-lag` for the command consumer group.
- The documentation of the alert list.

### Out of scope

- **The event-log gauges** (`oms.event_log.inconsistent`, `oms.event_log.gaps`). Their alert comes
  with the completeness check (SPEC-0147), as the Goal says.
- **New metrics.** Every rule reads a meter that exists today.
- **Final thresholds.** They stay provisional; NFR targets are not agreed.
- **A real notification channel.** Notifications keep going to the `oms-webhook` contact point.
- **Changing `oms-dead-letters`.** It keeps firing for every dead letter; the new rule adds the
  name for one cause.
- **Lock timeouts as their own rule.** A lock timeout shows as a failed command attempt and is
  covered by `oms-commands-failed`; its runbook entry points to "Database waits".

## Acceptance Criteria

- **AC-1** — Given `oms_commands_consumed{outcome="failed"}` of one type rising by 11 within
  5 minutes, when the rules are evaluated, then `oms-commands-failed` fires with that type as a
  label and severity warning. With a rise of 10 it stays quiet.
- **AC-2** — Given `oms_commands_consumed{outcome="refused"}` of one type rising by 21 within
  10 minutes, when the rules are evaluated, then `oms-commands-refused` fires with that type. With a
  rise of 20, or with only applied commands, it stays quiet.
- **AC-3** — Given `oms_command_log_write_failures` rising by 1, when the rules are
  evaluated, then `oms-command-log-write-failures` fires as critical. With a flat counter it stays
  quiet, and it resolves once the counter has been flat for the rule's window.
- **AC-4** — Given `oms_outbox_pending` at 1,001 for 5 minutes, when the rules are evaluated, then
  `oms-outbox-backlog-size` fires. At 1,001 for 2 minutes, or at 1,000 for 5 minutes, it stays
  quiet.
- **AC-5** — Given `oms_end_of_day_failures{step,venue}` rising by 1, when the rules are
  evaluated, then `oms-end-of-day-failures` fires with the step and venue as labels.
- **AC-6** — Given `hikaricp_connections_timeout{service_name="oms-core"}` rising by 1, when
  the rules are evaluated, then `oms-database-pool-timeouts` fires. A counter that is absent (the
  service is down) does not fire it.
- **AC-7** — Given `kafka_dead_letters{exception="VenueFactRefusedException"}` rising by 1, when
  the rules are evaluated, then `oms-venue-fact-refused` fires with the topic as a label. A dead
  letter with another exception does not fire it.
- **AC-8** — Given a lag of the command consumer's group above the threshold of
  `oms-kafka-consumer-lag` for its `for` duration, when the rules are evaluated, then that rule
  fires with the group as a label.
- **AC-9** — Given the provisioned rule file, when the provisioning tests run, then every new rule
  loads into Grafana, carries `summary`, `description` and `runbook_url`, and its `runbook_url`
  points to a heading that exists in observability.md.
- **AC-10** — Given the test that checks rule expressions against known metrics, when it runs, then
  every metric the new rules read is one a service of the stack reports.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-core, oms-knowledge-base |
| Contracts (OpenAPI / Avro) | None |
| Data (tables, migrations) | None |
| Events / Kafka topics | None |
| Consumers (oms-ui, downstream) | The `alert-sink` container receives seven more kinds of notification. Nothing else |
| Knowledge base | `infrastructure/observability.md` (alert table, seven runbook sections), `log.md` (R-15 closed), CLAUDE.md (alert list) |

## Open Questions

- [resolved] Does the consumer lag need a new rule? → no. `oms-kafka-consumer-lag` (SPEC-0133)
  already watches every group. This ticket adds the rule test that proves it for the command
  consumer.
- [resolved] Rate or count for refused commands? → assumption: a count per type in a window.
  Refusals include redelivered duplicates, which are normal in small numbers; a count above 20 in
  10 minutes is not. The threshold is provisional.
- [resolved] Should a failed attempt alert at once? → assumption: no. A concurrency failure is
  retried and counts one failed attempt each time; ten within 5 minutes separates a retry from a
  command that keeps failing.
- [resolved] One rule for all dead letters or one per cause? → assumption: keep `oms-dead-letters`
  and add one rule for refused venue facts, the one cause with its own operator procedure
  (SPEC-0135).
- [deferred] Further facts refused while `oms-venue-fact-refused` is firing raise no new
  notification. → The rule carries the topic, not the order, so that it stays one alert. The
  runbook tells the operator to list all refused facts. A notification per fact needs a label per
  order, which would not be bounded.
- [resolved] Which names do the rules read? → the series names as Mimir stores them. The services
  push their meters over OTLP, and a counter arrives without the suffix `_total`:
  `oms_commands_consumed`, `oms_command_log_write_failures`, `oms_end_of_day_failures`,
  `hikaricp_connections_timeout`. The existing rules and dashboards read them the same way.
