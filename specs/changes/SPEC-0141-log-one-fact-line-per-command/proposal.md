# Proposal — SPEC-0141: Log one fact line per command

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

The command path logs the business fact of each command, but under about twelve INFO lines per
command. This ticket fixes findings R-23 and R-13 of the
[architecture review](../../../oms-knowledge-base/architecture/assessments/architecture-review-2026-12-16.md).

- **Volume.** The review counted about twelve INFO lines for one fill: the full command on arrival
  (`CommandListener`: `New command: …`, `CommandController`: `Received command: …`), the processor
  and pipeline starts, one line per task, the pipeline summaries and the listener's result. The
  relay adds one line per published message. At the target of 1,000 fills per second that is about
  15,000 lines per second, each exported to Loki.
- **The create's fact is spread out.** `Recorded NEW_ORDER v1 for order …` has no account, symbol,
  side, quantity or price. Those are in other lines.
- **Payloads at INFO.** Both entry points log the whole command at INFO, as the `toString` of a
  Java object. That text is hard to read and cannot be sent again.
- **Ids are in the MDC only on the Kafka path.** `CommandListener` sets `commandId` and
  `correlationId`. A REST command and a scheduler command have neither. `orderId` is in the MDC
  only while `CommandAuthorizer` checks the role.
- **A retried lock timeout is an ERROR per attempt** (noted from SPEC-0136). `TaskOrchestrator`
  logs it at ERROR with a stack trace on every attempt, while the Kafka retry listener logs the
  same retry at WARN.

The maintainer added on 2026-12-19 that incoming requests should be available as JSON that is easy
to read and that a tool can replay.

If nothing is done, the fact an operator looks for stays hard to find, and log volume becomes a
cost at the target load.

## What Changes

- **One INFO line per applied command.** It names the command type, the order, the event version
  and the business fields:
  - a create: account, symbol, side, quantity, order type and price;
  - a fill: `execId`, `lastQty`, `lastPx`, `cumQty`, `leavesQty` and the resulting state;
  - every other command: the resulting state, and for a replace the new quantity and price.
- **One WARN line per refusal**, with the reason.
- **One INFO line per repeat.** A redelivered duplicate is expected under at-least-once delivery.
- **One ERROR line per fault**, with the stack trace once.
- **One WARN line per retried concurrency failure**, without a stack trace. A lock timeout, a
  deadlock or an optimistic conflict that will be retried is not an ERROR. It becomes one when the
  error policy gives up on the command.
- **These move to DEBUG:** the step lines of the tasks, the processor and pipeline starts and
  summaries, the relay's `Published …` line.
- **The command payload is logged as JSON by a logger of its own.**
  - One line per arriving command, whose message is the command as a JSON object in the form the
    command API accepts.
  - The logger is at DEBUG, so it is silent by default. The compose stack switches it on.
  - A tool can send the line's JSON to `POST /api/command/execute` to replay the command.
- **The MDC carries `commandId`, `correlationId`, `orderId` and `commandType` for every entry
  point**: REST, Kafka and the schedulers. `CommandDispatcher` sets them and clears them. Each line
  logged while a command runs carries them as attributes in Loki.
- The log pattern's correlation block is unchanged.

## Scope

### In scope

- The log lines of the command path in oms-core: the entry points, the dispatcher, the processors,
  the task orchestrator, the tasks and the outbox relay.
- The MDC for all three entry points.
- The payload logger and its switch in the compose stack.
- [Logging and Tracing](../../../oms-knowledge-base/architecture/patterns/logging-and-tracing.md)
  and the Logs section of observability.md.

### Out of scope

- **Keeping payloads beyond log retention.** The durable record of what a command asked for is
  `order_events` for applied commands and `command_log` for refused ones (SPEC-0146).
- **The replay tool itself.** Mission control gets it in a later ticket; this ticket makes the
  lines replayable.
- **The other services' logs** (streaming service, simulator, price service).
- **The query path, the schedulers' own summary lines and the startup logs.**
- **Removing the catch-and-wrap blocks in the tasks** beyond what one ERROR line per fault needs.
- **Log sampling or rate limits.**

## Acceptance Criteria

Lines are counted on the command path: the loggers of the entry points, the dispatcher, the
processors, the orchestrator, the tasks and the relay, with the payload logger at its default
level.

- **AC-1** — Given a MARKET create over REST that is accepted, when it has committed, then exactly
  one INFO line was logged on the command path. It contains the command type, the order id, the
  event version, the account, the symbol, the side and the quantity.
- **AC-2** — Given a fill over Kafka that is applied and published, when the relay has published
  its messages, then exactly one INFO line was logged on the command path. It contains the order
  id, `execId`, `lastQty`, `lastPx`, `cumQty`, `leavesQty` and the state.
- **AC-3** — Given a command the order's state does not allow, when it is refused, then exactly one
  WARN line with the reason was logged, and no INFO and no ERROR line.
- **AC-4** — Given a fill redelivered with the same `execId`, when it is acknowledged as a repeat,
  then exactly one INFO line says so, and no WARN and no ERROR line was logged.
- **AC-5** — Given a command whose task throws a `NullPointerException`, when it fails, then exactly
  one ERROR line was logged and the stack trace appears once.
- **AC-6** — Given a command that meets a lock timeout and is retried, when the attempt fails, then
  one WARN line without a stack trace was logged and no ERROR line.
- **AC-7** — Given a command over REST, a command over Kafka and an expiry from the scheduler, when
  each runs, then every line logged during its dispatch carries `orderId` and `commandType` in the
  MDC, and `commandId` and `correlationId` when the command has them.
- **AC-8** — Given a thread that has finished one command, when it runs the next, then none of the
  four MDC keys of the first command is present before the second sets its own.
- **AC-9** — Given the payload logger at DEBUG, when a command arrives over REST or Kafka, then one
  line is logged whose message parses as JSON, and posting that JSON to the command API on a fresh
  database is accepted as the same command.
- **AC-10** — Given the payload logger at its default level, when commands arrive, then no line
  contains a command's payload.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-core, oms-knowledge-base |
| Contracts (OpenAPI / Avro) | None |
| Data (tables, migrations) | None |
| Events / Kafka topics | None |
| Consumers (oms-ui, downstream) | Anyone who searches Loki for the removed INFO lines. In this repository: the smoke-test scripts and mission control's AI investigation, if they match on a line's text; checked in the design. Root `docker-compose.yml` gets the payload logger's switch |
| Knowledge base | `architecture/patterns/logging-and-tracing.md`, `infrastructure/observability.md` (Logs), `log.md` (R-23 and R-13 closed) |

## Open Questions

- [resolved] Payloads at DEBUG, or JSON at INFO as the maintainer asked on 2026-12-19? → both
  needs are met by a payload logger of its own: JSON lines that can be replayed, silent by default
  because of the volume at the target load, and switched on in the compose stack where the tests
  run. The durable record is the database (SPEC-0146).
- [resolved] Is a repeat a refusal? → assumption: it is logged at INFO, not WARN. The command log
  still records it as REFUSED. A WARN per redelivered duplicate would bury real refusals.
- [resolved] What level is a concurrency failure inside a task? → WARN without a stack trace, per
  attempt. The error handler logs the one ERROR when it gives up.
- [resolved] Should `orderId` join the log pattern's correlation block? → assumption: no. The MDC
  is exported as attributes, so Loki can filter on it, and the console pattern stays as it is.
- [deferred] Should the payload line leave out the account? → Payloads at DEBUG are off outside
  the development stack. Masking is decided with the entitlement work, if payload logging is ever
  switched on in production.
