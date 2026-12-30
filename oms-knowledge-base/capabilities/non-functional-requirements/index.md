# Non-functional Requirements

One quality requirement per document (NFR-nnn), with its metric, target, implementation status and capability.

Part of [the parent section](../index.md). Back to the [knowledge base index](../../index.md).

## Documents

- [NFR-001 Idempotent command handling](NFR-001-idempotent-command-handling.md) — A command delivered more than once has exactly one effect. *(implemented)*
- [NFR-002 Concurrency on orders](NFR-002-optimistic-concurrency.md) — Concurrent commands on one order or order tree never overwrite each other: they wait for the row lock, and a command that loses is retried or answered 409. *(implemented)*
- [NFR-003 Complete audit trail of order changes](NFR-003-auditability.md) — Every order state change is recorded in the event log, in the same transaction as the change, with who caused it. *(implemented)*
- [NFR-004 Reliable, ordered event publication](NFR-004-reliable-publication.md) — Every committed order change reaches Kafka at least once, and the messages of one order arrive in order. *(implemented)*
- [NFR-005 No silently dropped commands](NFR-005-dead-letter-failed-commands.md) — A command from Kafka that keeps failing is retried and then parked on a dead-letter topic, never dropped. *(implemented)*
- [NFR-006 Order latency is measured](NFR-006-order-latency-measurement.md) — Time to acknowledge, OMS processing time, market round trip and time to market are measured for orders. *(implemented)*
- [NFR-007 Observable command processing](NFR-007-observability.md) — Every service exports traces, metrics and logs, and a command can be followed from its entry through its tasks to the published message. *(partial)*
- [NFR-008 Orders can be rebuilt from their events](NFR-008-replayability.md) — Replaying the event log reproduces every order exactly. *(implemented)*
- [NFR-009 Knowledge retrieval quality](NFR-009-knowledge-retrieval-quality.md) — Knowledge base search returns the right document among the top five results for the golden queries with keyword search. *(implemented)*
- [NFR-010 Backward-compatible contracts](NFR-010-contract-compatibility.md) — Avro schemas and OpenAPI contracts change only in backward-compatible ways, unless a breaking change is versioned and announced. *(partial)*
- [NFR-011 Run several oms-core instances safely](NFR-011-several-instances.md) — oms-core can run as several instances against one database without losing ordering, duplicating scheduled work or applying a command twice. *(implemented)*
- [NFR-012 Every API needs a token](NFR-012-every-api-needs-a-token.md) — An API answers only a caller with a valid bearer token; health, build information and the API documentation are the exceptions. *(partial)*
- [NFR-013 Account data stays separate](NFR-013-account-data-stays-separate.md) — A reader gets only the orders, executions and events of the accounts that the token names. *(implemented)*
- [NFR-014 Kafka commands are authenticated](NFR-014-kafka-commands-are-authenticated.md) — A command on the Kafka topic is accepted only from a known producer that may send its type. *(not-implemented)*
- [NFR-015 Waits are bounded](NFR-015-waits-are-bounded.md) — No command waits without limit for a database lock, a statement, an idle transaction or a connection. *(implemented)*
- [NFR-016 A price outage cannot stall commands](NFR-016-a-price-outage-cannot-stall-commands.md) — When the price service is slow or down, orders that need a price are refused quickly and all other commands go on. *(implemented)*
- [NFR-017 Sustained throughput](NFR-017-sustained-throughput.md) — The stack sustains the target rate of orders and executions without a growing backlog. *(not-implemented)*
- [NFR-018 No stream event is lost with several instances](NFR-018-no-stream-event-is-lost-with-several-instances.md) — With several streaming instances, each subscriber of a running instance gets every event of its orders in order. *(implemented)*
- [NFR-019 A slow subscriber cannot exhaust the service](NFR-019-a-slow-subscriber-cannot-exhaust-the-service.md) — The events waiting for one stream subscriber are limited; at the limit its stream ends with an error. *(implemented)*
- [NFR-020 History is never lost by archiving](NFR-020-history-is-never-lost-by-archiving.md) — Archiving deletes a closed order from the primary only after the replica is proven to hold the same rows. *(implemented)*
- [NFR-021 The replica is fresh](NFR-021-the-replica-is-fresh.md) — The query service reports itself down when its replica is further behind the primary than the limit. *(implemented)*
- [NFR-022 One Kafka error policy in every service](NFR-022-one-kafka-error-policy-in-every-service.md) — Every service that uses Kafka retries, classifies and dead-letters failures by the same shared policy. *(implemented)*
- [NFR-023 Old events stay readable](NFR-023-old-events-stay-readable.md) — Stored events of every older schema version can be read by the current code, and the stored rows are never rewritten. *(implemented)*
- [NFR-024 Amounts are exact](NFR-024-amounts-are-exact.md) — Prices and quantities with eight decimal places pass from command to storage, query and message without rounding. *(implemented)*
- [NFR-025 Readable contrast in the UI](NFR-025-readable-contrast-in-the-ui.md) — Text in the admin UI has enough contrast with its background to be read. *(implemented)*
- [NFR-026 The provider key stays in the price service](NFR-026-the-provider-key-stays-in-the-price-service.md) — Only the price service holds the market data provider's API key, and no response or log line shows it. *(implemented)*
- [NFR-027 Provider requests stay within the budget](NFR-027-provider-requests-stay-within-the-budget.md) — The price service sends no more requests to the market data provider than its daily and per-minute budget allows. *(implemented)*
- [NFR-028 Every metric is visible and every alert works](NFR-028-every-metric-is-visible-and-every-alert-works.md) — Each metric that a service registers is on a dashboard, and each alert rule queries a known metric, fires at its threshold and has a runbook. *(implemented)*
- [NFR-029 Backup and disaster recovery](NFR-029-backup-and-disaster-recovery.md) — After the loss of the primary database the OMS is restored within an agreed time, and no more than an agreed amount of data is missing. *(not-implemented)*
- [NFR-030 Signed-in users survive an identity provider outage](NFR-030-signed-in-users-survive-an-identity-provider-outage.md) — oms-core goes on accepting valid tokens while the identity provider is down, once it has read the signing keys. *(implemented)*
- [NFR-031 The live blotter keeps up](NFR-031-the-live-blotter-keeps-up.md) — The live blotter shows every update within a second under load and stays responsive over a long session. *(partial)*
- [NFR-032 A lost instance does not stop the service](NFR-032-a-lost-instance-does-not-stop-the-service.md) — When one instance of a service stops, another goes on with its work, and no accepted command or committed event is lost. *(partial)*
- [NFR-033 Connections are encrypted](NFR-033-connections-are-encrypted.md) — Traffic to and between the services, to Kafka and to the databases is encrypted, so that nobody on the network can read orders or tokens. *(not-implemented)*
