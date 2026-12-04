# Design — SPEC-0090: Generate compact client order ids in order entry

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

- The order entry ticket lives in `oms-ui/frontend/src/services/orderTicket.ts` (SPEC-0072). Its
  private `newClOrdId()` returns `UI-${crypto.randomUUID()}` (fallback
  `UI-<Date.now() base36>-<Math.random() base36>`), and `newTicket()` stamps it on every new ticket.
- `oms-ui/frontend/src/components/OrderEntry.tsx` holds the ticket in state, keeps its clOrdId on
  **Retry** and takes a fresh one (`newTicket().clOrdId`) after a successful submit or **Reset**.
  `toOrderCreateCmd` copies `ticket.clOrdId` into the `OrderCreateCmd`.
- oms-core enforces uniqueness of `(session_id, cl_ord_id)` (`002-order-idempotency-constraint.yaml`)
  and the UI treats a duplicate refusal of its own clOrdId as "an earlier attempt was applied"
  (`isOwnDuplicate`), so uniqueness across browsers sharing `OMS-UI` matters.
- Existing tests: `orderTicket.test.ts` → `newTicket (SPEC-0072 AC-4)`; `OrderEntry.test.tsx` →
  `OrderEntry (SPEC-0072)` AC-1 (command contents) and AC-4 (retry/new/reset). Both only check
  `/^UI-/`.
- Read: `oms-knowledge-base/ui/order-entry.md` (Submitting → clOrdId), the contract
  `oms-cmd-api.yml` (`clOrdId`: string, `minLength: 1`).
- Closest example: the existing `newClOrdId()` itself; the change replaces its body and makes it
  testable, nothing else in the ticket flow moves.

## Approach

Replace the UUID with `UI-YYMMDD-XXXXXXXX` (18 characters), e.g. `UI-261203-7K4M2Q9D`:

- `YYMMDD`: the browser's **local** date when the id is made.
- `XXXXXXXX`: a 40-bit number written as 8 Crockford base32 characters, alphabet
  `0123456789ABCDEFGHJKMNPQRSTVWXYZ` (no `I`, `L`, `O`, `U`). 32^8 = 2^40 exactly, and 2^40 is far
  below 2^53, so plain JS number arithmetic is exact.
- The 40-bit number is `(base + n) mod 2^40`, where `base` is drawn **once per generator** (i.e.
  once per page load) from a cryptographic random source, and `n` counts the ids this generator has
  made. So within one browser tab ids never repeat (until 2^40 ids), and across tabs each tab owns
  a random run of consecutive values; two tabs collide only if their runs overlap.
- Random source: `crypto.getRandomValues` over 5 bytes when available; otherwise `Math.random()`
  (two draws, 20 bits each). The generator never throws for a missing `crypto`.

Code, all in `orderTicket.ts` (no new file):

```ts
const CROCKFORD = '0123456789ABCDEFGHJKMNPQRSTVWXYZ';
const SPACE = 2 ** 40;

/** 40 random bits as a number in [0, 2^40); crypto when the browser has it, Math.random otherwise. */
function randomBase(): number { … }

/** Makes compact clOrdIds; one generator per page, so ids from one tab never repeat. */
export function createClOrdIdGenerator(
  base: number = randomBase(),
  now: () => Date = () => new Date(),
): () => string {
  let n = 0;
  return () => {
    const d = now();
    const yymmdd = pad2(d.getFullYear() % 100) + pad2(d.getMonth() + 1) + pad2(d.getDate());
    return `UI-${yymmdd}-${toCrockford((base + n++) % SPACE, 8)}`;
  };
}

const newClOrdId = createClOrdIdGenerator();
```

`newTicket()` keeps calling `newClOrdId()`; its signature and behaviour are unchanged.
`OrderEntry.tsx` is not changed.

Mapping of the proposal's What Changes:
- compact, `UI-`-prefixed, ≤ 20 chars, unambiguous alphabet, date part → `createClOrdIdGenerator`;
- ticket behaviour unchanged → `newTicket` / `OrderEntry.tsx` untouched, proven by the existing
  SPEC-0072 AC-4 tests with a stricter format assertion;
- KB → `ui/order-entry.md`.

## Contract Changes

None — `clOrdId` stays `type: string, minLength: 1` in `oms-cmd-api.yml`; only the values oms-ui
chooses change.

## Data & Persistence

None — `cl_ord_id` is `VARCHAR(255)`; the shorter ids fit, existing rows are not touched.

## Events & Messaging

None — the clOrdId flows through the existing command, events and outbox unchanged; only its value
is shorter.

## Domain, State & Orchestration

None — no state, validation or error handling changes. The duplicate-refusal handling
(`isOwnDuplicate`) keys on the clOrdId string and works with any format.

## Alternatives & Decisions

- **Decision — `UI-YYMMDD-` + 8 Crockford base32 characters.**
  - Rejected: keep the UUID but shorten it (e.g. first 8 hex characters). Only 32 bits, no date,
    hex is less dense, and a truncated UUID is still random-looking noise.
  - Rejected: time-based only (`UI-HHMMSSmmm`). Two browsers submitting in the same millisecond, or
    one browser with a coarse clock, collide; no defence beyond the clock.
  - Rejected: a server-issued sequence. Needs a new oms-core endpoint and a contract change for a
    UI-only concern (P-17), and the ticket needs its id before the first, possibly failed, send.
- **Decision — random per-tab base plus a counter, not a fresh random value per id.** With a fresh
  40-bit value per id, 100,000 ids in one tab collide with probability ≈ 0.45 %, which would make
  AC-3 flaky and is a real (if small) risk. The counter makes ids from one tab strictly distinct;
  across tabs a collision needs two tabs' runs to overlap, probability ≈ (runs' total length) /
  2^40 per pair. Consecutive ids from one tab differ in the last characters, which is acceptable
  (and makes a trader's own orders easy to tell apart in sequence).
- **Decision — date part is the local date**, as the proposal assumed; uniqueness does not depend
  on it, it is only there for people.
- **Decision — keep the generator in `orderTicket.ts`** and export `createClOrdIdGenerator` for
  tests, rather than a new module: it is ~25 lines and belongs to the ticket.
- No new dependency and no build change.

## Risks & Mitigations

- **Cross-browser collision** shows a trader another order as "created by an earlier attempt".
  Mitigation: 40-bit random base per tab; with 100 tabs each entering 1,000 orders, the chance that
  any two runs overlap is about 100²/2 × 2,000 / 2^40 ≈ 1e-5. Proven per AC-4 for two generators.
- **Weak randomness in old browsers** (Math.random fallback). Only affects browsers without Web
  Crypto, which oms-ui's supported browsers all have; the fallback is there so the form never
  breaks (AC-5).
- **Jest/jsdom `crypto`**: tests remove and restore `globalThis.crypto` around the AC-5 test so
  other tests are unaffected.
- **Someone parses the old UUID format**: grep shows no consumer parsing `UI-<uuid>`; only the
  `UI-` prefix is asserted, and it is kept.

## Test Strategy

All tests are Jest (react-scripts) in `oms-ui/frontend`.

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | unit | `orderTicket.test.ts` → `compact clOrdId (SPEC-0090)` › `is UI- plus unambiguous upper-case characters, at most 20 long` | `newTicket().clOrdId` matches `^UI-[0-9A-HJKMNP-TV-Z-]+$`, exactly `^UI-\d{6}-[0-9A-HJKMNP-TV-Z]{8}$`, length ≤ 20 |
| AC-2 | unit | `orderTicket.test.ts` → `compact clOrdId (SPEC-0090)` › `carries the local date after UI-` | generator with `now = new Date(2026, 11, 3, 23, 30)` (local) gives `UI-261203-…`; also a single-digit month/day pads (`2027-01-05` → `270105`) |
| AC-3 | unit | `orderTicket.test.ts` → `compact clOrdId (SPEC-0090)` › `100,000 ids from one generator are distinct` | 100,000 calls with a frozen clock → `new Set(ids).size === 100000`; plus wrap-around near 2^40 stays in the alphabet and 8 characters |
| AC-4 | unit | `orderTicket.test.ts` → `compact clOrdId (SPEC-0090)` › `two generators at the same instant share no id` | two `createClOrdIdGenerator()` with the same frozen `now`, 10,000 ids each, intersection empty |
| AC-5 | unit | `orderTicket.test.ts` → `compact clOrdId (SPEC-0090)` › `works without Web Crypto` | with `globalThis.crypto` set to `undefined`, `createClOrdIdGenerator()()` does not throw and matches AC-1; crypto restored afterwards |
| AC-6 | component | `OrderEntry.test.tsx` → `OrderEntry (SPEC-0072)` › `a retry keeps the clOrdId, a new order gets a new one` and `a reset gives a new clOrdId` | existing assertions (same on retry, different after success / reset) plus each sent clOrdId matches the AC-1 format |
| AC-7 | component | `OrderEntry.test.tsx` → `OrderEntry (SPEC-0072)` › `submits a limit order and shows the new order id` | `cmd.order.clOrdId` matches `^UI-\d{6}-[0-9A-HJKMNP-TV-Z]{8}$` (was `/^UI-/`) |

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No contract touched; oms-ui only |
| P-02 | Specification before code, generated models only | comply | The contract already allows any non-empty clOrdId; the new format is specified in `ui/order-entry.md` and this design before code |
| P-03 | Never edit generated code | comply | Only hand-written `orderTicket.ts` and tests change |
| P-04 | Contracts evolve compatibly | n/a | No contract change |
| P-05 | Every state change is recorded in the event log | n/a | No server-side state change |
| P-06 | Kafka only through the transactional outbox | n/a | No messaging change |
| P-07 | Schema changes through new Liquibase changesets | n/a | No schema change; ids fit `VARCHAR(255)` |
| P-08 | Concurrency and idempotency are explicit | comply | Idempotency key `(sessionId, clOrdId)` kept; per-tab counter plus 40-bit random base keeps ids unique (Risks, AC-3/AC-4) |
| P-09 | Commands and queries stay separate | n/a | No API change |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No state transitions |
| P-11 | Layering and conventions | comply | Generator stays in the ticket service module `orderTicket.ts`, following the existing pattern |
| P-12 | Jackson 3 only | n/a | No Java code |
| P-13 | Errors and validation follow the framework specs | n/a | No error or validation change |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Tests per AC above, written and failing before the generator changes |
| P-15 | Observability | n/a | Front-end id format only; no new flow |
| P-16 | Security | comply | Web Crypto randomness; no secrets; ids are not security tokens |
| P-17 | Simplicity and dependencies | comply | ~25 lines, no new dependency or file; alternatives recorded above |
| P-18 | Modules build standalone | comply | oms-ui verify commands (`npm test`, gradle check) run in verify |
| P-19 | Documentation follows behaviour | comply | `ui/order-entry.md` clOrdId line updated |

## Knowledge Base Updates

- `oms-knowledge-base/ui/order-entry.md` → Submitting › clOrdId: `UI-YYMMDD-XXXXXXXX` (local date,
  8 Crockford base32 characters from a per-page random base plus a counter), and why it is unique
  enough; retry/reset behaviour unchanged.
