# Design — SPEC-0174: Recover the blotter after a stream error

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

- **`components/StreamingBlotter.tsx`** subscribes in one effect, which runs again when the filter, the snapshot option or `reconnectTick`
  changes. Each run empties the rows first (`resetRows`). `handleStreamError` only sets the error text; `handleStreamComplete` only ends
  "Loading snapshot...". The status is the state of the shared connection, so it stays `connected`.
- **A lost connection** is handled: `RSocketStreamingService` reconnects after 3, 6, 12, 24, then every 48 s, and a blotter whose stream has died
  subscribes when the state is `connected` again (SPEC-0056).
- **Retry** and **Connect** are both `handleReconnect`, which closes the shared connection and opens it again.
- **The snapshot** is collected aside in `services/rowStore.ts` and shown in one grid transaction at `SNAPSHOT_END` (SPEC-0057).
- **A token** is fetched for every subscription, in `RSocketStreamingService#openStream` (SPEC-0105).
- **A refused filter** (SPEC-0170) ends the stream with its reason. The client can tell it from other errors only by its text.
  `TradeBlotterController#refused` passes the exception on, and RSocket sends it as `APPLICATION_ERROR`.

Read: `ui/admin-ui.md` (Blotter Data Modes), `capabilities/real-time-streaming.md`, `architecture/context/streaming-service.md`, FR-031.

## Approach

**1. oms-streaming-service: a code for a refused filter.** `TradeBlotterController#refused` answers with
`new CustomRSocketException(0x301, message)`. The text stays as it is. RSocket reserves codes from `0x301` for applications.

**2. oms-ui, `RSocketStreamingService`:** `onError` gets a `StreamError` (new, in `types/streaming.ts`): an `Error` with the server's text and an
optional `code`. `isRefusedFilter(error)` is true for `0x301`.

**3. oms-ui, the wait:** `services/backoff.ts` has `backoffDelay(attempt, base)`: `base × 2^min(attempt − 1, 4)`. The connection and the blotter
both use it, with the base from the streaming configuration (3 s).

**4. oms-ui, `StreamingBlotter`:** a new state for the stream, next to the one of the connection:

```mermaid
stateDiagram-v2
  [*] --> Live
  Live --> Waiting: stream ends, connection up
  Waiting --> Trying: wait is over, or Retry, or connection back
  Trying --> Waiting: ends before it delivers (longer wait)
  Trying --> Live: it delivers (rows swapped, wait back to 3 s)
  Live --> Refused: filter refused
  Trying --> Refused: filter refused
  Refused --> Trying: filter changed
  Waiting --> Trying: filter or snapshot option changed
```

- **State.** `notLive: { reason: string | null; refused: boolean } | null`. Null means live. `error` stays for what is not about a stream
  (configuration, metadata, connection).
- **A stream ends** (`onError` or `onComplete`, one function `streamEnded(reason, refused)`): `notLive` is set, a half-read snapshot is dropped,
  and unless the filter was refused a timer is started. A stream that completes has the reason "The server ended the stream".
- **The timer** raises `reconnectTick` if the connection is `connected` at that moment. If it is not, the blotter leaves it to the
  existing handling, which subscribes when the connection is back. The timer is cleared at the start of every subscription, by
  Disconnect and when the blotter is unmounted. It runs while the blotter is paused or hidden.
- **A subscription for the same thing keeps the rows.** The effect compares filter and snapshot option with those of the rows on
  screen. Unchanged: the rows stay, and the store collects the new snapshot as a replacement. Changed: the rows go at once, as today, the old
  reason goes, and the wait starts from 3 s again.
- **It delivers** when its snapshot ends. A subscription without a snapshot has no such sign, so it counts as delivering with its first
  event or when it has been open for 3 s. Then the rows, the event counter and "N of M" are replaced together, `notLive` becomes null and the
  attempt counter 0.
- **Retry** (in the note) raises `reconnectTick` at once, starts the wait from 3 s again and does not touch the connection. While the
  connection itself is down, the button reads Connect and does what it does today.

**5. oms-ui, `RowStore`:** `beginSnapshot({ replace: true })` keeps the held rows. `endSnapshot()` then empties the store and adds the collected
rows, so that the next delta is one transaction: rows of both are updated, new ones added, others removed. `abandonSnapshot()` drops what was
collected and changes nothing else.

**What the user sees**

| State | Status | Note |
|---|---|---|
| Live | `connected` | none |
| Waiting, Trying | `not live` (colour of `reconnecting`) | "These rows are not live: <reason>. Trying again." and **Retry** |
| Refused | `not live` (colour of `error`) | "<reason>. Change the filter to continue.", no Retry |
| After a filter change, before it delivers | `not live` | "Loading snapshot...", as today |
| Connection down | the connection's state, as today | the note, if the stream had ended; **Connect** |

The note has `role="alert"`, so a screen reader announces it.

## Contract Changes

None in OpenAPI or Avro. The error of a refused filter changes its RSocket code from `0x201` to `0x301`; its text is unchanged. oms-ui is the only
client that is known to read it.

## Data & Persistence

None — nothing is stored.

## Events & Messaging

None on Kafka. More subscriptions after a failure: one try per blotter after 3, 6, 12, 24, then every 48 s.

## Domain, State & Orchestration

No order state. The state of a stream is shown above.

## Alternatives & Decisions

- **D1 — An own state for the stream, not a changed connection state.** The connection is shared by all blotters and dialogs, and it is up.
- **D2 — A code for the refusal, not its text.** Text changes with wording. Rejected as well: checking the filter in the UI first, which would be a
  second set of rules.
- **D3 — Retrying is the blotter's task, not the service's.** Only the blotter knows when a subscription has delivered, and that it must keep its
  rows. The order detail dialogs use the same service and stay as they are (out of scope).
- **D4 — The rows also stay when the connection comes back**, because it is the same subscription. Before, the grid was empty until the snapshot
  arrived. The proposal leaves the reconnecting alone; this changes only what is shown meanwhile, and a second rule would be harder to explain.
- **D5 — Without a snapshot, 3 s without an error count as working.** The server sends nothing in a quiet market, so waiting for an event would
  leave a working blotter marked as not live.
- **D6 — No countdown in the note.** It would render every second and say little more than "Trying again".
- No new dependency and no build change.

## Risks & Mitigations

- **Old rows taken for live ones.** The status and the note say so from the moment the stream ends. The tests check both after each failed try.
- **Two streams in one blotter.** Every try goes through the one effect, whose cleanup ends the stream before; the async part already checks
  whether it was superseded. AC-7's test counts the open streams.
- **oms-ui is deployed before the streaming service.** A refused filter then has the old code and is tried again every 48 s at most. The reason
  is shown all the same. Deploy the service first.
- **A subscriber that is always too slow** gets a snapshot, falls behind and starts again, each time after 3 s. That is visible in the existing
  counter `oms.streaming.subscriber.overflow`.

## Test Strategy

oms-ui tests are Vitest with fake timers in `components/StreamingBlotter.test.tsx`, unless another file is named.

| AC | Level | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | component; unit | "subscribes again after 3, 6, 12, 24, 48 and 48 s"; `services/backoff.test.ts` "doubles up to sixteen times" | the time of each try |
| AC-2 | component | "says that its rows are not live and keeps them, also after failed tries" | status, note, rows |
| AC-2, AC-3 | unit | `services/rowStore.test.ts` "a replacement keeps the rows until it ends", "an abandoned replacement changes nothing" | one delta with adds, updates and removes |
| AC-3 | component | "a recovery replaces the rows in one step" | exact rows, counters, no note, `connected`; the next error waits 3 s |
| AC-3 | component | "without a snapshot a recovery starts empty" | after an event, and after 3 quiet seconds |
| AC-4 | component | "another filter that works clears the error" | no change of the connection |
| AC-5 | component | "Retry subscribes only this blotter" | two blotters; no `disconnect` call; the other subscription is the same object |
| AC-6 | component | "a refused filter is not tried again until it changes" | no try within 10 minutes; one after the change |
| AC-6 | unit; integration (RSocket) | `RSocketStreamingService.test.ts` "passes on the code of a refusal"; `EntitledStreamIntegrationTest#aRefusedFilterEndsTheStreamWithItsReason` (extended) | code `0x301` and the text |
| AC-7 | component | "a pending try is cancelled by Disconnect, a filter change and unmounting" | at most one open stream at any time |
| AC-8 | unit | `RSocketStreamingService.test.ts` "every subscription carries a token fetched for it" | two subscriptions, two tokens |
| AC-9 | component | "a stream that completes is treated like one that fails" | as AC-1 and AC-2 |

Changed tests: "resets the window and event counter and re-subscribes on reconnect" (the rows now stay until the new snapshot), and SPEC-0170's "shows
why a filter was refused, and loads the next one" (the error now carries the code).

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No contract changes |
| P-02 | Specification before code, generated models only | n/a | No contract or model changes |
| P-03 | Never edit generated code | n/a | No generated file is touched |
| P-04 | Contracts evolve compatibly | n/a | No contract changes |
| P-05 | Every state change is recorded in the event log | n/a | No order state changes |
| P-06 | Kafka only through the transactional outbox | n/a | Nothing is published |
| P-07 | Schema changes through new Liquibase changesets | n/a | No schema change |
| P-08 | Concurrency and idempotency are explicit | n/a | No update or idempotency rule changes |
| P-09 | Commands and queries stay separate | n/a | No command or query changes |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No state transition changes |
| P-11 | Layering and conventions | comply | The service carries the error, the store swaps the rows, the component decides; the controller only maps the error |
| P-12 | Jackson 3 only | comply | No JSON code changes in Java |
| P-13 | Errors and validation follow the framework specs | comply | The refusal keeps its text and gets a code of its own |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | See Test Strategy; each test is written first |
| P-15 | Observability | comply | A refusal is still one warning; the overflow counter shows repeated failures |
| P-16 | Security | comply | Each try carries a fresh token; the server checks it as before |
| P-17 | Simplicity and dependencies | comply | No library; one backoff function for connection and blotter |
| P-18 | Modules build standalone | comply | Each module is checked on its own |
| P-19 | Documentation follows behaviour | comply | See Knowledge Base Updates |

## Knowledge Base Updates

- `ui/admin-ui.md`: what happens when a stream ends, the texts, Retry against Connect, the rows on a reconnect.
- `capabilities/real-time-streaming.md`: an overflow or a failed snapshot is followed by a new try; the code of a refused filter.
- `architecture/context/streaming-service.md`: "shows it and reconnects" becomes what now happens.
- `capabilities/functional-requirements/FR-031-live-blotter.md`: recovery. `oms-streaming-service/README.md`: the error code. `log.md`: one entry.
