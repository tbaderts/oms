---
id: SPEC-0136
title: Bound lock, statement and connection waits
type: fix
status: done
awaiting:
autopilot: false
modules: [oms-core, oms-knowledge-base]
approvals: [proposal]
owner: Toni Badertscher
created: 2026-12-17
blocked_from:
blocked_reason:
---

# SPEC-0136 — Bound lock, statement and connection waits

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

No command waits without a bound. The pool's connections set lock_timeout (a few seconds), statement_timeout and idle_in_transaction_session_timeout, and the Hikari connection-timeout is well under 30 s. A lock timeout on the tree lock or on the account limit row is retried as a concurrency failure, as CommandBackOffs already intends, and a test shows it. Closes R-4. (Review 2026-12-16)

## Log

- 2026-12-17 created
- 2026-12-17 10:38 — autopilot on
- 2026-12-17 10:40 — autopilot switched off: no progress after 2 continuation prompts at stage proposal
- 2026-12-17 10:42 — proposal gate passed; awaiting human approval
- 2026-12-17 10:42 — autopilot on
- 2026-12-17 10:43 — proposal approved by Toni Badertscher
- 2026-12-17 10:43 — proposal → design
- 2026-12-17 10:45 — autopilot switched off: no progress after 2 continuation prompts at stage design
- 2026-12-17 10:50 — design → plan
- 2026-12-17 10:50 — blocked: Design ready for review (design.md) before planning. Key decisions: D1 limits set in the connection's start-up options (Hikari data-source-properties), not init SQL or ALTER ROLE; D2 four millisecond values under oms.database with DB_*_MS variables; D3/D4 a start-up guard (idle limit above the relay's drain timeout, lock limit below statement limit), 0 switches a limit off; D5 migrations on their own connection, with the lock limit and without a statement limit; D6 the FAILED command-log row is skipped when no connection can be had; D8 the orchestrator still logs a lock timeout at ERROR per attempt (left to SPEC-0141). Unblock to continue, or leave a note with changes.
- 2026-12-17 10:55 — unblocked → plan
- 2026-12-17 10:56 — autopilot on
- 2026-12-17 10:56 — plan → implement
- 2026-12-17 11:00 — autopilot switched off: no progress after 2 continuation prompts at stage implement
- 2026-12-17 11:17 — reopened at design: Implementation showed two things the design has wrong or lacks: (1) with no connection the transaction of CommandDispatcher.dispatch cannot begin, so the failure never reaches dispatchBound and nothing waits for the pool a second time; change 4 (CommandLogWriter.notLogged) is unnecessary. (2) pgjdbc takes an options parameter in the URL before the pool's property, so DB_URL with options would silently drop the limits; the guard must refuse it.
- 2026-12-17 11:17 — autopilot on
- 2026-12-17 11:17 — design → plan
- 2026-12-17 11:17 — plan → implement
- 2026-12-17 11:45 — verify run: pass
- 2026-12-17 11:46 — implement → verify
- 2026-12-17 12:00 — reopened at design: Independent review, confirmed by a new test (LockTimeoutIntegrationTest#fillDuringAProjectionRebuildIsRetriedNotDeadLettered fails: REST 500): a lock timeout that surfaces at CommandDispatcher's entityManager.flush() is a raw jakarta.persistence.PessimisticLockException, not Spring's ConcurrencyFailureException, so a fill during a projection rebuild would be dead-lettered after the retry window. The design's 'nothing in the classification' is wrong for that path. Also from the review: MigrationConnection silently ignores spring.liquibase.url/user/password; a connection timeout of 0 lifts the pool bound without a WARN.
- 2026-12-17 12:00 — autopilot on
- 2026-12-17 12:01 — design → plan
- 2026-12-17 12:01 — plan → implement
- 2026-12-17 12:13 — reopened at design: Review round 2: D12 (leave the projection rebuild under the statement limit) departs from the approved proposal's resolved question ('a job that needs longer gets its own limit'); the rebuild reads whole tables, so it gets its own limit. Also: an options parameter in spring.liquibase.url must be refused like one in DB_URL, now that MigrationConnection uses that URL.
- 2026-12-17 12:13 — autopilot on
- 2026-12-17 12:13 — design → plan
- 2026-12-17 12:13 — plan → implement
- 2026-12-17 12:38 — verify run: pass
- 2026-12-17 12:38 — implement → verify
- 2026-12-17 12:39 — verify → done
- 2026-12-17 12:39 — autopilot off
- 2026-12-25 08:56 — archived
