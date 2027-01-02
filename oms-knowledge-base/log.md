# Knowledge Base Log

## 2027-01-02

Mission Control has a logo, and its UI looks like oms-ui (SPEC-0207). It repeats the design tokens, and a test compares them:
[Look of the UI](tools/mission-control.md#9-look-of-the-ui). Its README explains load runs, the scenario suite, the faults and the
stack verification with illustrations.

The scenario suite injects faults (SPEC-0202): the venue repeats, loses, reorders or exceeds an answer, busts or corrects a fill; the
broker stops; an order is locked. `spec verify` runs them for every ticket that changes the order flow.
[Testing](delivery/testing.md#faults) says what they prove and how each fault ends.

An id that comes again with other content is no longer taken for a repeat (SPEC-0205). A fill under a used `execId` or `commandId`
with another quantity, price or execution was acknowledged and lost; now it is dead-lettered and its order held. REST answers such a
command with the new problem type `conflicting-repeat`. What is compared:
[Same id, other content](architecture/concepts/idempotence.md#same-id-other-content).

An order id is used once (SPEC-0204). A create that brings the `orderId` of a current or archived order is refused: 400 over REST
instead of a retryable 409, and acknowledged over Kafka instead of retried without end. See
[Refuse a used order id](capabilities/functional-requirements/FR-104-refuse-a-used-order-id.md). Databases keep their orders in the upgrade.

A command that arrives while the schema registry cannot be reached is retried for two minutes before it is dead-lettered
([Consuming](architecture/patterns/kafka-messaging.md#consuming-oms-core-commands)). TD-35 and TD-36 are closed.

## 2027-01-01

The ports of the local stack are reachable from the same computer only (SPEC-0201). Existing containers get the new ports when
they are created again, which deletes what Kafka, Keycloak and the
telemetry stores hold. How to do it, and access from
another device or from containers outside the stack:
[Who can reach the ports](infrastructure/local-docker-stack.md#who-can-reach-the-ports).

A test can tell the simulated venue how to answer one order: reject, delay, fill a part, cancel the rest (SPEC-0200). The
[control API](architecture/context/exchange-simulator.md#45-instructions-for-one-order) is off by default and on in the compose
stack. The scenario suite uses it in four new scenarios.

First release, 0.1.0 (SPEC-0199). All Gradle modules have one version, `CHANGELOG.md` describes each release, and a check
holds both; the steps are on [Continuous Integration and Delivery](delivery/ci-cd.md#making-a-release). Each service's jar
is now `build/libs/application.jar`.

`spec verify` runs the scenario suite (SPEC-0198). A ticket that changes the order flow or mission-control gets the module
`stack`, which builds and starts the services, runs the scenarios and stops what it started. It needs Docker and takes about
3 minutes: [Testing](delivery/testing.md#in-spec-verify).

## 2026-12-31

Mission Control has a scenario suite: `npm run test:stack` drives single orders through the running stack and checks Kafka, the query
API and the event log (SPEC-0197). When to add a scenario, and how, is on
[Testing](delivery/testing.md#scenario-suite-on-the-running-stack). The [Software Factory](delivery/software-factory.md#decisions-made)
records two changed decisions.

**Breaking, and every database must be recreated:** the version of an order has one name (SPEC-0190). oms-core refuses to start on a
database that holds orders; see [Resetting the database](infrastructure/local-docker-stack.md#resetting-the-database). The command API
is 4.0.0, the query API 5.0.0, and all event topics and the `commands` topic have new schemas.

| Before | Now |
|---|---|
| `txNr`, `eventVersion` of an order; `eventId` on `oms_orders` | `version` |
| `eventVersion` of a command result or command log entry; `aggregateVersion` | `orderVersion` |
| `expectedVersion`, `causedByVersion`, `bustedAtVersion` | `expectedOrderVersion`, `causedByOrderVersion`, `reversedAtOrderVersion` |
| `version` of a command | `apiVersion` |
| `transaction` of an order event | `command` |
| `key` of an outbox message | `messageKey` |

`eventId` is now the id of the order event, on all three Kafka messages and in the order event log. **A client that still sends
`expectedVersion` loses its check without an error.** See [ADR-009](architecture/decisions/ADR-009-order-version-naming.md).

## 2026-12-30

**Breaking:** a fill with its order is only published on `oms_order_executions` and no longer stored (SPEC-0191). The table
`order_execution_projection`, `GET /api/query/executions` and `POST /actuator/projections/{name}/rebuild` are gone; the query API is
4.0.0. Fills are read with `/executions/search`; the messages did not change. **Stop every oms-core instance before the upgrade**, because an old one still
writes to the dropped table. The replica drops it once it has caught up
([Dropping a replicated table](architecture/concepts/retention-and-archive.md#dropping-a-replicated-table)). FR-054, FR-069 and TD-19 are gone with it, and so are the
pages on projections: see [Messages with their own payload](domain/model/outbox-message.md#messages-with-their-own-payload) and the
[Message API](domain/interfaces/message-api.md#execution-messages).

A push is followed up until CI has passed (SPEC-0187): `node tools/ci-status/ci-status.mjs push` waits for the runs of a commit and
names what failed, and a new Claude Code session is told when the last nightly build failed. See
[After a push](delivery/ci-cd.md#after-a-push). CI now also runs the oms-ui lint, the `okf-check` tests and `check-kb-refs`, and a test
fails when a command of the local gate is missing there.

Search with embeddings is measured (SPEC-0186, with the figures of KS-0019): of 30 queries in everyday words, keyword search answers
33 % and hybrid search 70 %; golden queries reach 100 % with both. See
[Measuring search quality](tools/knowledge-server.md#measuring-search-quality). Folders can be
[left out of search](tools/knowledge-server.md#leaving-folders-out-of-search): **set `KB_REPO_SEARCH_EXCLUDE=storyboards`** in the
`.env` of the knowledge server.

The pages are connected by typed relations (SPEC-0185): `specifies`, `decidedBy` and `dependsOn` in a `relations` block. An agent
or a reader gets from a capability to its specification and from there to the decision behind it; see
[Knowledge Graph](semantic-layer/knowledge-graph.md#from-a-capability-to-the-decision-behind-it). The checker verifies names,
targets and types, and warns about a page without a relation. Restart the knowledge server to see them.

Reviews can be recorded in `verified`; only a person adds a `human:` entry
([Trust](okf-conventions.md#trust)). The [Knowledge Server](tools/knowledge-server.md#embeddings-ollama-or-openrouter) page describes embeddings
through OpenRouter.

## 2026-12-29

oms-core keeps its tradable instruments in step with the price service's listing (SPEC-0182). Every hour it adds newly listed
symbols, deactivates delisted ones and reactivates those listed again; it refuses a
listing that would deactivate more than 10 % or is older than seven days.
The archive replica now receives the instruments, so **a changeset that writes `instrument` rows needs `context: primary`**.
See [Reference Data](domain/model/reference-data.md#the-instrument-sync). TD-18 is resolved.

The knowledge base describes the system as it is (SPEC-0184). Reviews, assessments, target-architecture and design papers of things that
were never built are gone; their open points are in the
[debt register](architecture/technical-debt/technical-debt-register.md), which holds only open debt, and their measurements in
[Performance Measurements](architecture/performance-measurements.md). Old ids of the pages that were merged still resolve as aliases.

- **New pages:** [Core Architecture](framework/core-architecture.md), [CQRS](framework/cqrs.md), [Event Log](framework/event-log.md),
  [Idempotence](architecture/concepts/idempotence.md), [Event Sourcing](architecture/concepts/event-sourcing.md) and
  [Order Tree Handling](domain/concepts/order-tree.md).
- **Complete catalogue:** every endpoint, stream, job and screen belongs to a [capability](capabilities/index.md) through its new key
  `features`, and a test checks it. Functional requirements go up to FR-102, non-functional ones up to NFR-033.
- **New checks:** pages may name only classes that exist, and review documents are refused.
- **Next steps for the semantic search:** [suggestions](semantic-layer/semantic-suggestions.md), ranked.

## 2026-12-28

The [Order Lifecycle](domain/concepts/order-lifecycle.md) page shows the transitions the state machine has (SPEC-0183). It
listed four that the code refuses, such as NEW → REJ, left out UNACK → EXP and the closes at end of day, and said that a fill
before the acknowledgement is processed. A test in oms-core now compares the page with the state machine. The SLA page says
what the `leg` tag holds. TD-6 and TD-10 are resolved; no behaviour changed.

The OMSLab logo has its name as outlines, "OMS" bold and "Lab" lighter and green, so it looks the same on every computer
(SPEC-0181). The favicon is a simplified flask that stays readable at 16 pixels. New in `.github/readme/`: the sources of the
GitHub avatar and link preview. See [Design System](ui/design-system.md).

**Breaking:** all Java packages, Gradle groups and Avro namespaces moved from the generator's placeholder package to `org.omslab`
(SPEC-0180). The core's package is now `org.omslab.core` and the UI server's `org.omslab.ui`; the others keep their last name.
Rebuild and restart all services together, and [reset the database](infrastructure/local-docker-stack.md#resetting-the-database)
of a stack that ran before: old outbox rows and messages name classes that are gone. The subjects of the commands changed with
their names; topics, APIs, tables and metrics did not.

The project is called OMSLab (SPEC-0179): an open-source order management system and a platform for AI-augmented development. The
admin tool, its browser tab and the README carry the name and a new logo, a lab flask that fills in steps, in place of the
invented company Acme Capital. Modules, containers and APIs keep their names. See [Design System](ui/design-system.md).

**Breaking:** a market order can no longer go to the venue at a price worse for the client than the client order's limit
(SPEC-0178). `OrderPlaceCmd` with such a price, or with a type that has no limit (MARKET, MARKET_ON_CLOSE, STOP) for a LIMIT or
STOP_LIMIT client order, is refused with `placement-refused`; so is a replace that moves a placed market order's price beyond
the limit. Before, both were sent. Senders that place MARKET orders for limit clients have to change. Command API 3.11.0. See
[Order Capture](capabilities/order-capture.md#client-orders-and-market-orders).

Several instances of the streaming service can run on one Kafka (SPEC-0176). Each start has a consumer group of its own, so every
instance reads every event; before, two instances shared the events, and each blotter missed half of them. `CONSUMER_GROUP` is
gone. An instance reports ready, and accepts subscriptions, once it reads both topics, and a lost consumer goes on where it
was. The lag alert ignores the groups of stopped instances, and a new one, `oms-streaming-not-reading`, reports when none
runs. See [Streaming Service](architecture/context/streaming-service.md#several-instances-spec-0176).

## 2026-12-27

An enum field can be filtered on several values at once (SPEC-0175): "One of" in the Filter Builder, `state__in=NEW,UNACK,LIVE`
in both searches (query API 3.7.0), and the operator `IN` for a stream. Before, open orders took one blotter for each state.
Deploy oms-core, then the streaming service, then oms-ui. See [Query API](domain/interfaces/query-api.md).

A live blotter whose stream ends recovers by itself (SPEC-0174). It says that its rows are not live, keeps them on screen,
subscribes again after 3 to 48 s and swaps the rows when the new snapshot is in. Before, it read `connected` over rows that
no longer moved until the user pressed Retry, which also cut every other blotter's stream. A refused filter has an error code of its
own and is not tried again. Deploy the streaming service before oms-ui; the other way round, a refused filter is tried again
every 48 s until the service follows. See [Admin UI](ui/admin-ui.md#blotter-data-modes).

A large snapshot misses no order when others change while it is read (SPEC-0173): the streaming service reads on from the
last row's id, a new filter of both searches (query API 3.6.0), instead of by page number. The blotter never replaces a
row by an older version of it. Deploy oms-core before the streaming service. See
[Real-time Streaming](capabilities/real-time-streaming.md#what-a-snapshot-contains-when-orders-change-meanwhile-spec-0173).

The instructions for AI agents are in one place, a shorter `CLAUDE.md`; the GitHub Copilot instructions and the `@oms`
agent are gone. [AI-Augmented Development](delivery/ai-augmented-development.md) is rewritten around Claude Code,
the spec workflow and the MCP servers in use.

An order in the blotter's snapshot carries its reject reason and its notices (SPEC-0172), as a live one does. The streaming
service did not read them from the search response, so both were empty until the next live update. A test now checks every
field that the blotter shows, from the response to the event. See
[Real-time Streaming](capabilities/real-time-streaming.md).

A blotter keeps its whole filter over a reload and between Live and History (SPEC-0171): both bounds of a range and
every rule on a field. Before, an upper bound was lost, and rows were shown that the filter excluded. A reopened date rule
shows its local time. See [Admin UI](ui/admin-ui.md#5-state-persistence-flow).

A filter gives the same answer in the live stream as in the search (SPEC-0170): numbers by value, times in milliseconds,
equals with upper and lower case, every condition applied, also two on one field. Cash quantity can be filtered live,
a busted fill is judged by its stored values, and a filter that the stream cannot answer like the search is refused
with the reason instead of showing nothing. OR is gone; the search never had it. See
[Real-time Streaming](capabilities/real-time-streaming.md#what-a-stream-filters-on-spec-0170) and
[Query Engine](framework/query-engine.md).

A live blotter with a filter drops a row that no longer matches it (SPEC-0169): the streaming service sends a `LEAVE`
event for a row it had sent, and "Showing N of M" follows rows that enter and leave. Before, a filled order stayed in a
blotter filtered on `LIVE`. See [Real-time Streaming](capabilities/real-time-streaming.md#rows-that-leave-a-filter-spec-0169).

The PreToolUse hook refuses a shell line that ticks a box in `tasks.md` and runs `spec advance` (SPEC-0177), so that
the task progress of a ticket can be followed while the work goes on. See
[Spec-Driven Development](delivery/spec-driven-development.md).

The PreToolUse hook reads a shell line instead of searching it (SPEC-0165): it finds the spec commands that only a human
may run in any quoting, after `&&`, in `$( )` and in `bash -c`, and no longer refuses a commit message or a search
that mentions them. Its file rules ignore the case of a path. The check of the registered hooks is part of the build. See
[CI/CD](delivery/ci-cd.md).

## 2026-12-26

`spec verify` estimates a command's time from its 5 latest successful executions, kept in the repository's git
directory (SPEC-0164). Before, it took the last run of each ticket, so a command that had become slower showed an
old, short time. See [Spec-Driven Development](delivery/spec-driven-development.md).

The services no longer have a Prometheus endpoint or library (SPEC-0168): metrics leave over OTLP only, and
`/actuator/metrics/{name}` shows current values. The load suite reads its percentiles from Mimir
(`OMS_LOAD_MIMIR_URL`), the alert rule cases run on Mimir instead of promtool, and the developer cockpit's
Monitoring tiles are PromQL queries against Mimir (DC-0020). See
[Observability](infrastructure/observability.md).

`node specs/tools/reviewer-eval.mjs` measures how many seeded defects the `spec-reviewer` agent reports
(SPEC-0161). The baseline: 6 of 8 caught. See [Reviewer Eval](delivery/reviewer-eval.md).

`spec stats` reports process metrics from the ticket logs and evidence files: lead times, approval waits, verify
runs, reopens and blocks by cause, command durations (SPEC-0160). See
[Spec-Driven Development](delivery/spec-driven-development.md).

`spec verify` waits in a queue for a module that another run is using in the same checkout, and for a module marked
`heavy` (oms-core) in any worktree of the repository (SPEC-0158). See
[Spec-Driven Development](delivery/spec-driven-development.md).

The verify stage of a spec ticket starts with the reviews of the finished diff (code review, security review
where a security-relevant path is touched, acceptance review); the full `spec verify` run follows once their
findings are resolved, and the gate checks the record (SPEC-0156). See
[Spec-Driven Development](delivery/spec-driven-development.md).

Every answer of oms-exchange-simulator has a stable `commandId` (SPEC-0151): `<orderId>-ACK-<eventId>` for an
accept, `FILL-<execId>` for a fill. When an order event is replayed after a simulator restart, oms-core now
acknowledges the second accept as a duplicate; before, it was dead-lettered and held the order. Fills of the
`random` fill model can still differ on such a replay. See
[Exchange Simulator](architecture/context/exchange-simulator.md).

## 2026-12-25

Every string of every command has a maximum length, that of its column (SPEC-0150). A longer one is
refused before the database: `400` over REST; over Kafka refused at once and acknowledged, or kept as a
dead letter when the venue sent it. It was a `500`, or two minutes of retries that held the partition.
The error policy also dead-letters a database data exception (SQLState class 22) on its first failure.
The free `text` of a lifecycle command over Kafka is still cut instead. `commandId` may now have 255 characters over REST, as over Kafka. See
[Command API](domain/interfaces/command-api.md).

A dead-lettered command holds its order's tree (SPEC-0149, changelog 035): no later command that names an order of the tree is
applied until an operator has redriven the tree's dead letters, in their order. Held commands go to the dead-letter
topic as well, REST answers `409 key-held`, and the expiry and end-of-day jobs skip the order. A
consumer of `oms_orders` ignores a version it has passed, and the streaming service now does. This closes
findings R-7 and R-8 of the architecture review; see
[Kafka Messaging](architecture/patterns/kafka-messaging.md#held-behind-a-dead-letter) and the
[runbook](infrastructure/observability.md#oms-dead-letters).

A command and what is published for it are one trace (SPEC-0148): the outbox row stores the command's
`traceparent` (changelog 034), and the relay's publish span continues it, with its sampling decision. The consumers
continue that trace as before. This closes finding R-12 of the
architecture review; see
[Logging and Tracing](architecture/patterns/logging-and-tracing.md#crossing-service-boundaries).

The reconciler checks the versions of every order that got an event since its last run, not only of 60 sampled
ones, and the alert `oms-event-log-inconsistent` fires on any finding (SPEC-0147, changelog 033). The sample stays
for what versions do not show. This closes finding R-10 of the
architecture review; see
[Order Event](domain/model/order-event.md) and the
[runbook](infrastructure/observability.md#oms-event-log-inconsistent).

The command log keeps what was sent for every command that was not applied, has a `FORBIDDEN` row for a
command whose sender lacks the role, and a `REDRIVE` row for every operator redrive (SPEC-0146,
changelog 032). The query API returns the payload with the order's commands, and the order history in oms-ui
labels the new rows. This closes findings R-9 and R-11 of the
architecture review; see
[Command Log](domain/model/command-log.md). Retention of rows without an order is open as TD-24.

**BREAKING for REST clients of the command API:** every command except `OrderCreateCmd` must carry a
`commandId`; without one the answer is 400 (SPEC-0145). A fill the order already has is answered
`409 duplicate-command` like a repeated `commandId`, instead of 400. The event and outbox rows of a
command sent without a correlation id carry the root order id. oms-ui, mission control and the scripts
send only creates and are not affected; the request templates and the load suite's close pass were updated. This closes finding R-6 of
the architecture review; see
[Command API](domain/interfaces/command-api.md).

Mission Control can spread a run over several oms-core instances and accounts and stores what the stack did
during the run, and the compose stack has an optional second oms-core on port 8095 (SPEC-0144). The load test
these were built for is **not done yet**: the development laptop has too little memory for two instances. R-21
and R-22 of the architecture review stay open. See
[Mission Control](tools/mission-control.md#7-stepped-runs-and-the-write-cost-profile).

## 2026-12-24

An order keeps a running notional (SPEC-0143): a fill, bust or correction adds or takes off its own
`lastQty` × `lastPx` on the order and its client order, and `avgPx` is derived from it, unchanged in
value. No execution is summed on the fill path any more, so a fill costs the same however many came
before it. Changelog 031 backfills existing orders, replay completes older snapshots, and the
reconciler compares the notional with the executions. This closes finding R-20 of the
architecture review.

The outbox relay publishes a backlog at least twice as fast at the same batch size, measured on a
developer's machine (SPEC-0142). It reads a batch's snapshots and executions in one query each and deletes the published
rows in one statement, an index on `(order_id, version)` finds an event without reading the order's
other events, and the default batch size is 500 instead of 100. This closes finding R-19 of the
architecture review; see
Relay Throughput.

oms-core logs one line per command (SPEC-0141): what was applied with its business facts, why a
command was refused, or the fault with its stack trace, once. The step lines moved to DEBUG, every
line of a dispatch carries the command's type and the ids of the order and the command, over REST,
Kafka and the schedulers alike, and the payloads left the INFO log for a logger of their own that is
off by default. This closes findings R-13 and R-23 of the
architecture review; see
[Logging and Tracing](architecture/patterns/logging-and-tracing.md#one-line-per-command-spec-0141).
Searches for the old lines (`New command: …`, `Processed … from Kafka`, `Received command: …`,
`Recorded …`, `Published …`, `Pipeline execution completed …`, `Task … failed`) find nothing in the
new logs at INFO.

Seven conditions that oms-core measured without telling anyone now raise an alert (SPEC-0140):
failed and refused commands by type, command-log rows that could not be written, the size of the
outbox backlog, end-of-day failures, connection-pool timeouts and refused facts of the venue. Each
has a [runbook](infrastructure/observability.md#runbooks); the thresholds on counts are
provisional. Consumer lag already had its rule (SPEC-0133). This closes finding R-15 of the
architecture review, except for the
event-log gauges, whose alert comes with the completeness check (SPEC-0147).

## 2026-12-19

The plan for running the spec workflow with less supervision is written down as
[Software Factory](delivery/software-factory.md): the target picture, the rules that hold at every
stage, the building blocks, six stages with exit conditions, and the decisions made and open. It
is a plan; nothing from stage 1 on is built. Tickets that build a part of it cite the page.

## 2026-12-17

The SLA timers measure what they say (SPEC-0139). `time_to_ack` runs to the create's commit and
`oms_processing_time` to the broker's acknowledgement of the order's creation; a create that rolls
back records neither. A new histogram `oms_outbox_dwell{topic}` shows how long rows wait in the
outbox, the SLA histograms carry a bounded `venue` tag instead of `exDestination`, and orders by
state are one grouped count every 15 s on the scheduler leader. This closes findings R-14, R-16
and R-17 of the
architecture review; see
[Order SLA Monitoring](capabilities/order-sla-monitoring.md#behaviour) and the
[runbook](infrastructure/observability.md#oms-sla-latency).

A slow price service no longer holds a database connection (SPEC-0138). A MARKET create's reference
price is fetched before its transaction begins, once, and a circuit breaker stops calling the price
service after 5 consecutive failures for 30 s, refusing MARKET orders at once meanwhile. This closes
finding R-3 of the
architecture review; see
[FR-057](capabilities/functional-requirements/FR-057-enforce-pre-trade-limits.md#valuing-an-order),
[Price Service](architecture/context/price-service.md) and the
[runbook](infrastructure/observability.md#oms-pretrade-config-refusals). A separate connection budget
for REST and Kafka was not needed for this and is not done.

A refused or failed command uses one database connection, not two (SPEC-0137). The dispatcher ends
the command's transaction before it writes the `REFUSED` or `FAILED` row, so the order lock is
released first and refusing commands no longer wait on each other for a second connection when
the pool is nearly used up. This closes finding R-2 of the
architecture review; see
[Command Log](domain/model/command-log.md#how-it-is-written) and
[Transaction Handling](architecture/patterns/transaction-handling.md#outcomes).

No command waits for the database without a limit (SPEC-0136). Every session of oms-core's pool
has a lock limit (3 s), a statement limit (30 s) and an idle-in-transaction limit (60 s), and a
caller waits at most 5 s for a connection. A lock timeout is retried as a concurrency failure over
Kafka and answered `409` retryable over REST; oms-core refuses to start with limits that do not
fit the outbox relay. This closes finding R-4 of the
architecture review.
[Transaction Handling](architecture/patterns/transaction-handling.md#bounded-waits) has the limits
and the rules; [Observability](infrastructure/observability.md#database-waits-lock-statement-and-pool-timeouts)
says what an operator sees and does.

A fact the venue reports that oms-core refuses is kept for an operator (SPEC-0135). Over Kafka a
refused fill, accept, reject, cancel, cancel reject or replace that is not a repeat of something
applied goes to `commands.oms-core.DLT` at once, with its reason; the Dead letters view, the
redrive and the alert `oms-dead-letters` do the rest. A repeated fill is now refused as
`Execution already applied` before it is validated. This closes finding R-5 of the
architecture review.
[Kafka Messaging](architecture/patterns/kafka-messaging.md#consuming-oms-core-commands) has the rule and the
table of command types; the runbook is in
[Observability](infrastructure/observability.md#oms-dead-letters).

A pipeline task that fails with an exception is now a fault, not a refusal (SPEC-0134): the
processor rolls back and throws `PipelineFaultException`, so REST answers `500` and Kafka retries
or dead-letters the command instead of acknowledging it as `REFUSED`. This closes findings R-1 and
R-18 of the architecture review.
[Task Orchestrator](framework/task-orchestrator.md#error-handling) has the rule for tasks and
processors; [Exception Handling](framework/exception-handling.md),
[Kafka Messaging](architecture/patterns/kafka-messaging.md),
[Transaction Handling](architecture/patterns/transaction-handling.md) and
[Logging and Tracing](architecture/patterns/logging-and-tracing.md) say what each entry point does
with a fault.

## 2026-12-16

The OMS core stays without an event-sourcing framework:
[ADR-008](architecture/decisions/ADR-008-no-event-sourcing-framework.md) compares it with Axon
Framework 5 and records why. The
[Technical Debt Register](architecture/technical-debt/technical-debt-register.md) gained TD-19 to
TD-23, the gaps a framework would have covered, and the four November review findings it carried
unverified were checked against the code. The
convergence assessment has a
dated note with the Axon facts that are now known.

A code review of oms-core against ten architecture priorities:
OMS Core Architecture Review (2026-12-16),
with findings R-1 to R-23. The most serious, R-1: a fault inside a pipeline task is answered as a
business refusal, so a Kafka command that hits one is acknowledged and not retried.

The dashboards gained a cockpit and infrastructure coverage (SPEC-0133):
[Observability](infrastructure/observability.md) now describes the Cockpit row of OMS Overview, the
new OMS Infrastructure dashboard, the Kafka and Postgres metrics Alloy collects through
`kafka-exporter` and its built-in Postgres exporter, the alerts `oms-kafka-consumer-lag` and `oms-database-down` with their runbooks, and
`infrastructure-monitoring-check.ps1`. [Local Docker Stack](infrastructure/local-docker-stack.md)
lists the new `kafka-exporter` container and the database credentials Alloy now uses.

## 2026-12-11

A review of the whole knowledge base, together with the module documentation (SPEC-0117).
- **No archive.** The `archive/` folder is gone, and so is the withdrawn FR-034. A superseded
  document is deleted, and git history keeps it. `okf-check` now reports a deprecated page as
  something to delete. See [Knowledge Base Strategy](semantic-layer/knowledge-base-strategy.md).
- **Drift.** Every page whose cited sources had changed since its `updated` date was re-read
  against the code, corrected where it was wrong, and re-stamped. Among the corrections:
  - the System Context diagram;
  - the pipelines in [Execution Processing](capabilities/execution-processing.md);
  - the replace support in [Exchange Simulator](architecture/context/exchange-simulator.md);
  - the [Technical Debt Register](architecture/technical-debt/technical-debt-register.md).
- **Module READMEs.** Each service README now has the same sections (purpose, architecture, core
  features, run, configuration) and an SVG diagram. `tools/docs-check` checks them in CI. Loose
  module docs were folded into them, among them the streaming filter guide and the oms-ui notes.
- **Gone elsewhere.** These were deleted: `ARCHITECTURE-REVIEW.md`, the chat mode, the Manim
  animation scenes, the streaming service's `ANALYSIS.md` and oms-core's `readme.txt`. The
  mission-control design notes moved to `mission-control/docs/`.

[Mission Control](tools/mission-control.md) now listens on port 8099 by default, because kb-explorer
owns 8097 (SPEC-0118). `MC_PORT` still overrides it. `tools/docs-check` now reports a port that the
root README's Modules table gives to two owners, or to a tool that runs beside the OMS (`PORT-CLASH`).

The streaming service needs Kafka and has no mock mode (SPEC-0119). With `KAFKA_ENABLED=false` and
no other stream provider it now refuses to start with a message that says so, instead of Spring's
missing-bean error. Compose no longer passes the host's `KAFKA_ENABLED` to it, so a setting meant
for a host-native oms-core cannot stop the container. The module README's Configuration section
says this too.

TD-17 is resolved (SPEC-0120): the OpenAPI generator targets Spring Boot 4, with identical output.
The two test files that shipped in the oms-core and streaming jars are deleted, and the builds use
`layout.buildDirectory`. oms-contracts' `verifyBuildHygiene` keeps it that way. See the
[Technical Debt Register](architecture/technical-debt/technical-debt-register.md).

`spec verify` now checks the knowledge base (SPEC-0121, TD-14). The `oms-knowledge-base` module runs
`okf-check`, its tests, `check-kb-refs`, docs-check and the docs-check tests. A ticket whose modules
include `oms-knowledge-base` can no longer pass verify with it broken. See
[Continuous Integration and Delivery](delivery/ci-cd.md).

The OMS repository is MIT licensed (SPEC-0122), like knowledge-server and developer-cockpit: a root
`LICENSE`, a License section in the README and `"license": "MIT"` in every `package.json`.
docs-check reports a missing or altered licence, an unlinked section or an undeclared package.

## 2026-11-29

kb-server now serves a second knowledge repository next to this one: `openwiki`, the generated
code wiki at the repository root, written for people. Search spans both, every hit names its
repository, and the KB explorer browses both. This knowledge base stays the source for
specifications, requirements and decisions. See
[Knowledge Server](tools/knowledge-server.md#running-it-for-oms).

## 2026-11-28

The knowledge server and the KB explorer moved out of this repository into the general-purpose
[knowledge-server](https://github.com/tbaderts/knowledge-server) repository, as `kb-server` and
`kb-explorer` (SPEC-0080). Until now they lived here as `oms-mcp-server` and `oms-kb-explorer`.

- **Configured, not built in.** Neither knows about OMS any more. This knowledge base is one of the
  knowledge repositories kb-server is configured with. Its name is `oms-knowledge-base`, so every
  path, citation and alias is unchanged. See [Knowledge Server](tools/knowledge-server.md#running-it-for-oms).
- **No order tool.** The `searchOrders` MCP tool is gone and
  FR-034 is withdrawn.
  Agents use the [Query API](domain/interfaces/query-api.md) for live orders.
- **Citations.** Pages cite the moved code as GitHub links.
- **Retrieval eval.** The golden queries moved to `tools/retrieval-evals/oms-golden-queries.yaml`
  ([NFR-009](capabilities/non-functional-requirements/NFR-009-knowledge-retrieval-quality.md)).
- **Tokens.** The KB explorer keeps its own design tokens now
  ([Design System](ui/design-system.md#other-apps)).

## 2026-11-27

The `developer-cockpit/` folder is gone from this repository; the cockpit lives only in
[github.com/tbaderts/developer-cockpit](https://github.com/tbaderts/developer-cockpit), cloned next
to the OMS checkout. Pages cite its code as GitHub links, and the storyboard check runs from its
checkout with `--workspace ../oms`. See [Developer Cockpit](tools/developer-cockpit.md#a-generic-tool-configured-by-cockpityaml).

## 2026-11-26

Market data has its own service, the [Price Service](architecture/context/price-service.md)
(SPEC-0079, port 8098).
- **The key:** it is now the only holder of the Alpha Vantage key. oms-ui forwards its
  [Market Data API](domain/interfaces/market-data-api.md) to it, and the exchange simulator takes
  its reference prices from it. Neither calls Alpha Vantage any more.
- **Search:** answered from a local instrument list (`source: REFERENCE_DATA`), refreshed daily with
  one `LISTING_STATUS` request.
- **Quotes:** live within a self-enforced budget of 25 a day and 5 a minute. When no live price can
  be had, the answer is the last known close (`source: END_OF_DAY`, with its date). Closes come
  from a seed, from operator CSV files in the `eod/` folder and from every live quote.
- **Providers:** the comparison of free alternatives is in
  Market Data Providers (2026-11).

## 2026-11-25

The developer cockpit is a generic tool with its own repository,
[github.com/tbaderts/developer-cockpit](https://github.com/tbaderts/developer-cockpit) (SPEC-0076).
Everything OMS-specific it used to carry — knowledge-base and contract paths, code generation, the
API Explorer's oms-core convention, the Monitoring tiles — now comes from `cockpit.yaml` at the
repository root. Its Monitoring view checks all compose services and shows the order-flow metrics
as panels; the API Explorer works from the OpenAPI operations, with the order templates in
`tools/api-templates/`. See [Developer Cockpit](tools/developer-cockpit.md).

Every Kafka consumer and producer, in oms-core, the exchange simulator and the streaming service,
now follows one error policy (SPEC-0077). A failure that may succeed is retried with back-off for
`kafka.error-policy.retry-for` (2 minutes by default); one that cannot (a null pointer, permission
denied, a record that cannot be decoded) goes at once to `<topic>.<service>.DLT`, created at startup.
The outbox parks dead-lettered rows (`parked_at`, changelog 020), and `max-attempts` is only a
backstop. Each service has a test that fails when a Kafka client is not covered. See
[Kafka Messaging](architecture/patterns/kafka-messaging.md#error-policy-every-consumer-and-producer).

## 2026-11-24

oms-ui has an **Order Entry** tab (SPEC-0072): a new order's instrument, economics and account,
checked like oms-core checks them and sent as an `OrderCreateCmd` with one `clOrdId` per ticket.
Instrument lookup and quotes come from oms-ui's new [Market Data API](domain/interfaces/market-data-api.md):
Alpha Vantage when `ALPHAVANTAGE_API_KEY` is set (no bid/ask on its free tier), else the exchange
simulator's instruments. See [Order Entry](ui/order-entry.md).

The streaming service holds no orders or executions any more (SPEC-0071). Each subscription's
snapshot is read from the database through the query API (executions from the execution search),
so a deleted fill is no longer shown; live fills come from `oms_executions`, without their order.
The caches, their startup load from the projection (SPEC-0067), the cached fallback and the unused
routes `blotter.stream`, `orders.snapshot` and `executions.snapshot` are gone. See
[Streaming Service](architecture/context/streaming-service.md).

Stored fills have a contracted search (SPEC-0070): `GET /api/query/executions/search` filters,
pages and sorts the `executions` table like `/search` does orders, newest first, with a matching
count. oms-ui's REST execution blotter reads it, so its filters now apply. The hidden
`/api/executions` is gone (TD-3 resolved for executions). See
[Query API](domain/interfaces/query-api.md#execution-search).

Executions carry the FIX Instrument block (SPEC-0069): `symbol`, `securityId` and
`securityIdSource`, on the fill command, the `executions` table and the `Execution` record on
`oms_executions`. A fill without an instrument, or with one that differs from its order's, is
refused. The exchange simulator sends the order's instrument; stored fills were backfilled from
their order. The execution blotter offers `symbol` (a default column) and `securityId`. See
[Execution](domain/model/execution.md) and
[Execution Processing](capabilities/execution-processing.md).

The execution blotter offers only the execution report fields the OMS records (SPEC-0068):
`execId`, `orderId`, `execType`, `lastQty`, `lastPx`, `lastMkt`, `leavesQty`, `cumQty`, `avgPx`,
`transactTime` and `status`. `lastMkt` is now a default column. Never-filled fields (the day-order
statistics, `secondaryExecID`, `creationDate`, `execRefId`, `lastCapacity`) and internal ones
(`id`, `orderVersion`, `rootOrderId`, `bustedAtVersion`) are no longer offered; the APIs keep them.
See [Admin UI](ui/admin-ui.md).

## 2026-11-17

Streaming executions survive a restart (SPEC-0067). The
[streaming service](architecture/context/streaming-service.md#snapshots) loads the newest stored
fills from the query API at startup, so the executions snapshot is no longer empty after a restart.
`GET /api/query/executions` gained `order=newest`
([query API](domain/interfaces/query-api.md#fills-with-their-order)).

## 2026-11-16

The Developer Cockpit's Knowledge Base view shows one of **Document**, **Chat** or **Health** at a
time in its centre, instead of the chat in a narrow side panel. See
[Developer Cockpit](tools/developer-cockpit.md#kb-chat).

KB chat source and run details (SPEC-0065). Each chat answer now shows more about its sources and
its run:
- **Sources:** each source shows its best match (rank, score, section) next to its link. A toggle
  lists every match, with the query, the ranks and the excerpt.
- **Run details:** a collapsible section with what the run did (model, tokens, tool calls,
  duration, outcome, steps).

The [knowledge server](tools/knowledge-server.md)'s search hits now state their fused score and
their keyword and semantic ranks. Its knowledge base tools return their Markdown as written; before,
it was a JSON-encoded string with escaped line breaks.

## 2026-11-15

Knowledge base health (SPEC-0064). `okf-check` now warns about pages to review (`OMS-AGE` with
`review_after_days: 180`, `OMS-STALE`, `OMS-DEPRECATED`, `OMS-DRIFT` when a `repo:` source changed
after the page), prints a JSON report with statistics (`--json`), and adds missing index entries
(`--fix-indexes`). The Developer Cockpit shows each document's front matter and has a
**Health** panel. See [Schema and Constraints](semantic-layer/schema-and-constraints.md#freshness-warnings-spec-0064)
and [Developer Cockpit](tools/developer-cockpit.md#health).

[Design System](ui/design-system.md#modules) (SPEC-0060): the grid font sizes and the logo now
take their values from tokens, and the token rule covers the TS/TSX sources too. The grids register
only the AG Grid modules they use, checked by a real-grid test, which makes the main bundle 69 kB
smaller gzipped. Boolean columns filter on Yes/No with the Community text filter.

The OMS UI blotters became more comfortable to work in (SPEC-0059): right-aligned numbers, prices
with 2 to 8 decimals, FIX ExecType names, readable start-truncated ids, newest-first executions,
keyboard shortcuts (Escape, Enter, F, C, R, P), the Live / History mode names and one shared
toolbar. See [Admin UI](ui/admin-ui.md#formatting-toolbar-and-keyboard-spec-0059).

## 2026-11-14

Reorganised and reviewed the whole knowledge base (SPEC-0061). See the
review register for what happened to each of the 161 earlier
documents, and the [Knowledge Base Strategy](semantic-layer/knowledge-base-strategy.md) for the new
layout.

- **New sections.** [Capabilities](capabilities/index.md) (now with use cases, actors and the
  requirements), [Domain](domain/index.md) (model, concepts, interfaces),
  [Core Framework](framework/index.md), [Architecture](architecture/index.md) (context, concepts,
  decisions as ADR-001 to ADR-005, patterns, technical debt, assessments, illustrations),
  [Infrastructure](infrastructure/index.md), [User Interface](ui/index.md), [Tools](tools/index.md),
  [Software Delivery](delivery/index.md), [Semantic Layer](semantic-layer/index.md) and the
  Archive (`archive/`). The old folders `oms-concepts`, `oms-framework`, `oms-methodolgy`,
  `illustrations` and `interfaces` are gone; every moved document keeps its old id in `aliases`.
- **Reviewed against the code.** Wrong facts were corrected (stack versions, topic names, tables,
  MCP tools, the Qdrant claim); specifications describing more than is built got an implementation
  status banner (order lifecycle, replace, execution reporting, grouping, validation engine,
  exception handling, …); superseded documents were archived (the February review, the
  ReadySet-era read store and state store designs, the old OpenAPI guide, the February strategy,
  the old architecture specification, a generic role profile).
- **Written.** Implementation patterns (Kafka messaging, transaction handling, logging and tracing,
  service template, contract-first code generation), the technical debt register, the state store and
  query engine, infrastructure (local Docker stack, observability, Cozystack as planned), the design
  system, the market adapter (planned), delivery (spec-driven development, CI/CD, release), the
  knowledge graph and the schema and constraints.
- **Capability catalogue.** 8 actors and 22 use cases (UC-001 to UC-022); every requirement is
  exercised by a use case. New requirements FR-047 to FR-056 and NFR-011 for behaviour built since
  SPEC-0010 (command log, expected version, event metadata, reconciliation, order history, fills
  with order, expiry and end of day, several instances) and for this ticket. NFR-005 is now
  implemented, NFR-010 partial.
- **Tools.** The checker enforces the new layout, use cases, actors, ADR ids, review date, retired
  terms, archive and aliases; `check-kb-refs` finds dead references anywhere in the repository. The
  knowledge server resolves old paths and hides deprecated documents from search by default; the
  developer cockpit's Requirements view opens on the capability catalogue.

## 2026-10-31

`sessionId` is required by the command contract (SPEC-0034). `oms-cmd-api.yml` 2.0.0 marks
`Order.sessionId` required and non-empty, matching what oms-core already enforced. Over HTTP, a
body that breaks the contract is now answered with the `validation-failed` problem, which lists
each failing field. [FR-002](capabilities/functional-requirements/FR-002-validate-new-orders.md),
[error handling](framework/exception-handling.md) and
[OpenAPI contracts](architecture/patterns/contract-first-codegen.md) are updated.

## 2026-10-29

Storyboards (SPEC-0014): `storyboards/` holds process journeys that the Developer Cockpit reads,
presents, edits and exports. It is outside the OKF bundle (see the exception in
[okf-conventions.md](okf-conventions.md)) and has its own check, `npm run check:storyboards`.
The first storyboard, *Place and fill a client order*, follows an order from the trader through the
OMS and the exchange simulator to the blotter, with an evidence card pinned to the code it
describes. The [Developer Cockpit](tools/developer-cockpit.md) page describes the new view.

## 2026-10-28

The KB explorer is OKF-aware (SPEC-0012): a *Types* view (capabilities by maturity, requirements by
id) and a *Folders* view with status and trust filters, a metadata header on every document
(type, status, trust tier, staleness, keys, sources), a links / "cited by" panel, and links between
documents that open in the explorer. The MCP server adds `okf.sources` and
`/api/kb/documents/links`. New requirement
[FR-046](capabilities/functional-requirements/FR-046-okf-aware-kb-explorer.md).

## 2026-10-27

The MCP server now reads this bundle as OKF (SPEC-0011): its tools show each concept's type,
status, trust tier and staleness, search can filter by type, tag and status, whole-document reads
list links and "cited by", and `index.md`/`log.md` are no longer treated as concepts. New
requirement [FR-045](capabilities/functional-requirements/FR-045-okf-aware-knowledge-tools.md); the
[Knowledge Services](capabilities/knowledge-services.md) gap on OKF metadata is closed.

Structured the knowledge base around what the OMS does (SPEC-0010): 19
[capabilities](capabilities/index.md) (12 implemented, 1 partial, 6 planned), 44
[functional](capabilities/functional-requirements/index.md) and 10
[non-functional requirements](capabilities/non-functional-requirements/index.md), [domain](domain/index.md)
concepts and a glossary, [interfaces](domain/interfaces/index.md) covering every API path, controller,
Kafka topic and Avro schema, and the [architecture](architecture/index.md) (system context,
components, decisions). Every new document cites the code, contracts and tests it describes
(`repo:` sources), is marked `draft` and machine-generated, and awaits human review. Findings
recorded as known gaps include: replace, execution bust/whack and quotes are specified or modelled
but not built; `order-replace.md` reads as current behaviour; a referenced SLA Measurement page
does not exist. The root index is reorganised by section; existing documents are unchanged.

Converted the knowledge base into an Open Knowledge Format (OKF v0.2) bundle (SPEC-0009). Every
document now has YAML front matter (`type`, `title`, `description`, `tags`, `status`, and
`version`/`updated` where the old header had them). Added a root `index.md` declaring
`okf_version: "0.2"`, an `index.md` per folder, this log, and
[Knowledge Base Conventions](okf-conventions.md) with the type vocabulary. Fixed broken links
between documents. No document was moved, renamed or marked as verified. The checker
`tools/okf-check` validates the bundle.
