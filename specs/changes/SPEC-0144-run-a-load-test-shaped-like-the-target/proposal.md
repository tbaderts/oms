# Proposal — SPEC-0144: Run a load test shaped like the target

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

No load run has had the shape of the target. These are findings R-22 and R-21 of the
[architecture review](../../../oms-knowledge-base/architecture/assessments/architecture-review-2026-12-16.md).

- The [load baseline of 2026-12-08](../../../oms-knowledge-base/architecture/assessments/load-baseline-2026-12-08.md)
  used one account (`load-account`), one fill per order, eight creates in flight and one oms-core
  instance. It measured 187 commands per second.
- The target is 200 orders and 1,000 executions per second. The ceilings that matter there are
  reasoned, not measured: the outbox relay's rate, the commit rate, and the account limit lock once
  the load is spread over many accounts.
- The write cost of one event is also only reasoned (R-21): the order is serialized three times,
  every update writes every column, `order_events` carries seven indexes plus the two of
  `order_event_keys`, and `saveAndFlush` sends each statement on its own.

The precondition the Goal names is met: SPEC-0139 moved the SLA timers after the commit and added
`oms.outbox.dwell`, so a run can now show outbox delay.

If nothing is done, a deployment is sized on reasoning, and write-path changes are made without
knowing which one pays.

## What Changes

- **Mission control can drive a run shaped like the target.**
  - A run spreads its orders evenly over a configured number of accounts.
  - A run can send its creates to more than one oms-core instance, in turn.
  - The run report adds, read from Mimir over the run's window: the relay's publish rate, the
    database commit rate, the account lock wait and the outbox dwell per topic.
- **The stack can run two oms-core instances** for a load run, as an option of the compose stack.
  The default stack stays as it is.
- **One documented run towards the target**: at least 50 accounts, at least 5 fills per order, two
  oms-core instances, stepped up to 200 orders per second or to the first rate the stack does not
  sustain.
- **A profile of the write cost per event** in the same run, for the four costs of R-21.
- **A dated assessment** in the knowledge base with the figures, the limiting hop at each step and,
  for each write cost, a verdict: change it or leave it. Each "change" is filed as a spec ticket.

This is a spike. Its result is measurements and a recommendation. It changes no behaviour of
oms-core.

## Scope

### In scope

- The run shape and the report figures in mission control.
- The two-instance option of the compose stack.
- The run, the profile and the assessment.
- Filing the follow-up tickets the assessment recommends.

### Out of scope

- **Fixing any ceiling the run finds.** Each fix is its own ticket.
- **Sizing a production deployment.** The run is on the development host; the assessment records
  the host and says what carries over.
- **Scenario tests, simulator control and fault injection in mission control.** Later tickets.
- **A load balancer in the default stack.**
- **Changing the oms-core load suite** (`LoadSuiteRunnerTest`). It stays as the baseline tool.

## Acceptance Criteria

- **AC-1** — Given a run configured with 50 accounts and 1,000 orders, when it completes, then
  every account received between 18 and 22 orders.
- **AC-2** — Given a run configured with two target instances, when it completes, then each
  instance received between 45% and 55% of the creates. A target host that is not on the allowlist
  is refused before any order is sent, as today.
- **AC-3** — Given a finished run, when its report is read, then it contains the achieved orders
  per second and executions per second, the relay's publish rate, the database commit rate, the
  account lock wait (p50 and p99) and the outbox dwell (p50 and p99 per topic) over the run's
  window. A figure whose metric returned no data is reported as missing, not as 0.
- **AC-4** — Given the stack started with its two-instance option, when both instances are up,
  then exactly one holds the relay leadership and both accept commands over REST and consume
  commands from Kafka.
- **AC-5** — Given the documented run, when the assessment is read, then it states for each rate
  step: the configured and achieved orders and executions per second, the four figures of AC-3,
  the consumer lag and the limiting hop. It records the commit, the images, the host and the run
  ids. A step that mission control flags as generator-limited is marked and not used for a
  conclusion.
- **AC-6** — Given a stack that does not sustain 200 orders per second, when the assessment is
  written, then it states the highest sustained rate and the hop that limited it. The ticket is
  still done: the ceiling is the result.
- **AC-7** — Given the profile, when the assessment is read, then for each of the four write costs
  (the three serializations of the order, the update of every column, the indexes of
  `order_events`, `saveAndFlush`) it states the measured share of a fill's time and a verdict. Each
  cost with the verdict "change" names the spec ticket filed for it.
- **AC-8** — Given the knowledge-base checker, when it runs, then the assessment page passes and
  is listed in the assessments index.

## Impact

| Area | Impact |
|---|---|
| Modules | mission-control, oms-core, oms-knowledge-base |
| Contracts (OpenAPI / Avro) | None |
| Data (tables, migrations) | None. The run uses the seeded accounts and limits (changelogs 027 and 028) |
| Events / Kafka topics | None |
| Consumers (oms-ui, downstream) | Root `docker-compose.yml` gets the two-instance option. Mission control's run configuration and report gain fields (additive); stored runs stay readable |
| Knowledge base | A new dated assessment and the assessments index, `tools/mission-control.md`, `log.md` (R-22 and R-21 closed, follow-ups named) |

## Open Questions

- [resolved] Which tool drives the run, mission control or the oms-core load suite? → mission
  control. It sends at a fixed rate whatever the response time, which a run towards a target rate
  needs, and the ticket names it as a module.
- [resolved] Should the run wait for SPEC-0142 and SPEC-0143? → yes. Both remove a cost that grows
  with the size of an order, and the review puts them before this run. Measuring first would
  mostly measure those two.
- [resolved] How do two instances get their load? → assumption: mission control sends to both in
  turn, and Kafka commands are split by the consumer group. No load balancer is added.
- [resolved] Is the development laptop a valid host? → assumption: yes for finding the first
  ceiling and the relative write costs, no for absolute sizing. The assessment says so.
- [deferred] Several fills per order need the simulator to slice orders. → SPEC-0124 added partial
  fills; the design checks that five slices per order can be configured for the load symbol and
  adds that setting if it is missing.
