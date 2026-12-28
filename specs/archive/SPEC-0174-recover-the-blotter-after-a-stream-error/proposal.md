# Proposal — SPEC-0174: Recover the blotter after a stream error

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

When a blotter's stream ends with an error while the connection stays up, the blotter stops and says
almost nothing about it.

- **When it happens.** oms-core cannot be reached for the snapshot, the subscriber fell too far behind
  (overflow), or the access token had expired.
- **What the trader sees.** An error line, and the status still reads "connected". The rows stay, look
  live and are frozen. The knowledge base says the blotter reconnects; it does so only when the
  connection itself is lost.
- **The error outlives its cause.** It is cleared only when the connection state changes. After a filter
  change that works, the old error is still there.
- **Retry does too much.** It closes the connection that all blotters and dialogs share, so one failed
  stream interrupts the others.

A frozen blotter that reads "connected" is the worst case for a trader: nothing suggests that the
prices, quantities and states are old. If nothing is done, a short outage of oms-core leaves every
blotter opened in that time without data until someone presses Retry.

Related pages: [Streaming Service](../../../oms-knowledge-base/architecture/context/streaming-service.md),
[Admin UI](../../../oms-knowledge-base/ui/admin-ui.md).

## What Changes

- **The blotter subscribes again by itself** when its stream ends, with an error or without, while the
  connection is up. It waits 3 s before the first try and doubles the wait up to 48 s, like the
  connection does. The wait starts again from 3 s once a subscription has delivered its snapshot.
- **It says that its rows are not live.** From the moment the stream ends until a new one delivers, the
  status does not read "connected", and a note says that the rows are not live and why.
- **The old rows stay on screen meanwhile** and are replaced in one step when the new snapshot is in.
- **The error goes away** as soon as a new subscription works, whatever started it.
- **Retry subscribes this blotter again at once**, without touching the shared connection.
- **A filter the server refuses (SPEC-0170) is not tried again.** The reason stays until the filter is
  changed.

## Scope

### In scope

- The live order and execution blotters, also while paused or hidden.
- Errors of the stream, and a stream that ends without an error while the connection is up.

### Out of scope

- **A lost connection.** It is already re-established with a backoff.
- **The order detail dialog.** It keeps the data it has; it can follow in a ticket of its own.
- **Avoiding the errors**: the overflow limit and the snapshot timeout stay as they are.
- **Signing in again.** Each try takes a fresh token; a user who is signed out is sent to the login as today.

## Acceptance Criteria

- **AC-1** — Given a live blotter on an open connection, when its stream ends with an error, then it
  subscribes again after 3 s without any action, and after 6, 12, 24, 48 and 48 s when the tries fail.
- **AC-2** — Given a blotter whose stream has ended, when no new snapshot has arrived yet, then the
  status does not read "connected", the note says that the rows are not live, and the rows shown before
  are still there, also after failed tries.
- **AC-3** — Given a blotter that recovers, when the new snapshot has ended, then the grid holds exactly
  the rows of the new subscription, the error and the note are gone, the status reads "connected", and
  a later error waits 3 s again.
- **AC-4** — Given an error on screen, when the user applies another filter and that subscription works,
  then the error is gone without a change of the connection.
- **AC-5** — Given two live blotters on the shared connection, one with an ended stream, when the user
  presses Retry there, then that blotter subscribes at once, the connection is not closed, and the other
  blotter's subscription is still the same.
- **AC-6** — Given a stream refused because of its filter, when time passes, then the blotter does not
  subscribe again; when the filter is changed, then it does.
- **AC-7** — Given a blotter waiting for its next try, when the user presses Disconnect, changes the
  filter, or leaves the page, then the pending try is cancelled, and no blotter ever has two streams.
- **AC-8** — Given a token that expired during the stream, when the blotter tries again, then the request
  carries a token fetched for that try.
- **AC-9** — Given a stream that completes without an error while the connection is up, when that
  happens, then the blotter behaves as in AC-1 and AC-2.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-ui, oms-streaming-service, oms-knowledge-base |
| Contracts (OpenAPI / Avro) | None |
| Data (tables, migrations) | None |
| Events / Kafka topics | None |
| Consumers (oms-ui, downstream) | oms-ui only. oms-streaming-service: the error of a refused filter must be recognisable, if SPEC-0170 has not already done that |
| Knowledge base | `ui/admin-ui.md`, `capabilities/real-time-streaming.md` (what Retry does), `architecture/context/streaming-service.md`, FR-031 |

## Open Questions

- [resolved] Do the old rows stay or go while the blotter is not live? → assumption: they stay, clearly
  marked. An empty blotter tells a trader less, and the tries may fail for a while.
- [resolved] With "Include Snapshot" off, what is shown after a recovery? → assumption: it starts empty,
  as every subscription without a snapshot does. The changes missed in between cannot be known, so old
  rows must not look live.
- [resolved] Do all blotters try at the same moment after an outage? → assumption: acceptable at this
  number of users. The wait can get a random part later.
