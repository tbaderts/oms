# Design — SPEC-0188: Decide refused replaces by order version

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

Paths are below `oms-core/src/main/java/org/omslab/core/`.

When a venue answers a market order's replace, `RippleToParentTask` (`service/tree/`) does two things in the answer's
transaction, under the root lock:

1. It appends the client order's own event through `OrderEventAppender`. For a refusal, `ParentEffects` makes that a
   `CHILD_REPLACE_REJ`, which names the market order in `caused_by_order_id`.
2. It calls `PendingRequestResolver.resolve`. If no market order is pending any more, this decides the client's replace.

To decide, the resolver takes the `id` of the client order's latest `REPLACE_REQUEST` event. It then asks
`OrderRepository.existsOpenChildRefusedReplaceSince` for a `REPLACE_REJ` event of an open market order with a higher
`id`. The two events belong to different orders, so their versions cannot be compared, and the query uses the ids. Ids
come from `order_event_seq` in blocks of 50 per instance (`model/OrderEvent.java`), so they follow commit order only
within one instance.

The closest example for a check in the build is `ArchitectureRules` with its tests and fixtures (SPEC-0109). The closest
example for a test with two instances is `OrderVersionTwoInstanceIntegrationTest` with `SecondInstance` (SPEC-0048).

Knowledge-base pages read: `domain/concepts/order-tree.md`, `NFR-011`.

## Approach

**Compare two events of the client order.** The refusal is already in the client order's own log, as
`CHILD_REPLACE_REJ`. Its version can be compared with the version of the client order's `REPLACE_REQUEST`. The versions
of one order rise by 1 in commit order on any number of instances.

```mermaid
sequenceDiagram
    participant B as Instance B
    participant C as Client order log
    participant A as Instance A
    B->>C: v3 REPLACE_REQUEST (id 51)
    Note over A: the venue refuses for market order M
    A->>C: v4 CHILD_REPLACE_REJ, caused by M (id 11)
    A->>C: is there a CHILD_REPLACE_REJ after v3 whose market order is still open?
    A->>C: v5 REPLACE_REJ (id 12)
```

The event of step 1 is flushed before the resolver runs, so the query sees it.

| Change | Where |
|---|---|
| The query reads the client order's `CHILD_REPLACE_REJ` events after a version | `repository/OrderRepository.java` |
| The resolver passes the request's version instead of its id | `service/tree/PendingRequestResolver.java` |
| Remove `existsByRootOrderIdAndEventAndIdGreaterThan` | `repository/OrderEventRepository.java` |
| New rule and its test | `ArchitectureRules`, `EventOrderArchitectureTest` (test sources) |

The query keeps its name, and its second parameter becomes the version:

```java
@Query("select count(e) > 0 from OrderEvent e, Order o where e.orderId = :clientOrderId "
        + "and e.event = org.omslab.core.model.Event.CHILD_REPLACE_REJ and e.version > :requestVersion "
        + "and o.orderId = e.causedByOrderId and o.state in (org.omslab.common.model.State.NEW, "
        + "org.omslab.common.model.State.UNACK, org.omslab.common.model.State.LIVE)")
boolean existsOpenChildRefusedReplaceSince(
        @Param("clientOrderId") String clientOrderId, @Param("requestVersion") long requestVersion);
```

If the client order has no `REPLACE_REQUEST` event, the resolver passes 0, as today: every refusal then counts.

**The build check** is a rule in `ArchitectureRules`, `ORDER_EVENTS_NOT_ORDERED_BY_ID`, with policy id P-08. It looks at
every method declared in a Spring Data repository of oms-core:

- **`@Query` text, JPQL or SQL.** It finds the aliases of `OrderEvent` and `order_events`. The rule is violated if
  `<alias>.id` stands next to a comparison (`=`, `<`, `>`, `<>`, `!=`, `in`, `between`), inside `min(` or `max(`, or in
  an `order by`. A native query on `order_events` without an alias is checked for a bare `id` in the same places.
  Selecting the id is allowed, as `FIND_UNCHANGED_SINCE` does in its `exists`.
- **Derived queries** of a repository for `OrderEvent`. The method name is parsed with Spring Data's `PartTree`. The rule
  is violated if a condition or the sort order uses `id`.

SQL outside repositories is not checked. The only use there is `ReplicaVerifier`, which sorts by id to get the same
checksum on both databases; that does not depend on commit order.

## Contract Changes

None — the decision is internal to oms-core.

## Data & Persistence

None — no table, column or index changes. The new query is served by `idx_order_events_order_id` and reads the events of
one order. The old one read the events of every market order in the tree.

Existing data needs no change: the client order has a `CHILD_REPLACE_REJ` for each refusal since client replaces exist
(SPEC-0023).

## Events & Messaging

None — the same events and messages are written, in the same order. Only the choice between `REPLACE` and `REPLACE_REJ`
becomes correct with several instances.

## Domain, State & Orchestration

- No new transition. PMOD still goes to REJ or to no cancel state, and `PendingRequestResolver` still checks it.
- The rule stays: a refusal counts if it came after the client's latest request and its market order is still NEW, UNACK
  or LIVE when the last answer arrives (SPEC-0023 D12).
- The decision still runs in the transaction of the last answer, under the root lock, so no other instance can add an
  event to the tree meanwhile.
- No new error responses.

## Alternatives & Decisions

- **D1: Compare versions within the client order's log.** Rejected alternatives:
  - *Compare each market order's refusal with its own `REPLACE_REQUEST`.* Correct as well, but it needs a second join from
    the client's request to each market order's request.
  - *Look only at the market order's cancel state `REJ`.* That state can come from an earlier refused request.
  - *Store a flag on the client order.* It needs a column and must be reset; the log already has the answer.
  - *Wait for ids that follow commit order (SPEC-0190).* The fault would stay until then, and the decision would still
    depend on how ids are numbered.
- **D2: Check queries with a rule in `ArchitectureRules`.** ArchUnit and Spring Data are already on the test class path.
  Rejected: a text search in `specs/policies/rules.json`, which cannot tell an order event's id from another `id`.
- **D3: The two-instance test lets the sequence decide the roles.** A test cannot choose which instance holds the higher
  block. It creates one order on each instance, sends the replace request through the instance with the higher event id
  and the venue's answers through the other. It then asserts that the request's id is higher than the refusal's. If the
  lower instance started a new block meanwhile, the test repeats the setup, at most three times. Rejected: changing ids
  with SQL, which would not prove the case with two instances.
- **D4: No entry in `oms-knowledge-base/log.md`.** The documented behaviour does not change.
- **D5: Changed during implementation: the rule allows an event id only in a select list.** The approach above lists
  the forbidden places. The acceptance review found forms that it missed, such as a bare `id` next to an alias, row
  values and `id(e)`. Now any use outside a select list is a violation, also in a join, and so is comparing it,
  sorting by it or taking its `min` or `max` inside a select list. An unqualified `id` in a query that reads order
  events counts as theirs. Not seen: a selected id that is sorted by its column alias, a `Sort` or `Pageable` passed
  at run time, SQL outside repositories, and Java code that compares `OrderEvent.getId()`.

## Risks & Mitigations

| Risk | Mitigation |
|---|---|
| A refusal without a `CHILD_REPLACE_REJ` on the client order would be missed | `RippleToParentTask` appends it before it calls the resolver, for every market order below a client order. AC-1, AC-3 and AC-4 run through the real pipeline |
| The rule reports correct code or misses a form | One fixture each for JPQL, native SQL, a derived condition and a derived sort order, and one fixture with allowed queries. The rule also runs on all repositories of oms-core |
| The two-instance test passes without the fault being possible | It asserts the ids before it checks the result, and it must fail on the old query first |

## Test Strategy

Test classes are below `oms-core/src/test/java/org/omslab/core/`. The AC-1 test and the rule are written first and must
fail on today's code. AC-2 to AC-5 describe what must not change, so their tests may already pass before the change.

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | integration | `ClientReplaceTwoInstanceIntegrationTest#refusalWithLowerEventIdKeepsClientPrice` (new) | Request id is higher than the refusal's id; price unchanged, cancel state REJ, last event `REPLACE_REJ` |
| AC-2 | integration | `ClientReplaceTwoInstanceIntegrationTest#confirmationOnTheOtherInstanceAppliesClientPrice` (new) | Same id precondition; new price, no cancel state, last event `REPLACE` |
| AC-3 | integration | `ClientReplaceIntegrationTest#refusalBeforeTheLastConfirmationKeepsClientPrice` (new) | Still PMOD after the refusal; after the confirmation the old price and `REPLACE_REJ` |
| AC-4 | integration | `ClientReplaceIntegrationTest#refusalOfAnOrderFilledMeanwhileDoesNotDecide` (new) | The refusing market order is FILLED; the client order takes the new price, last event `REPLACE` |
| AC-5 | integration | `ClientReplaceIntegrationTest#earlierRefusalDoesNotCountForALaterReplace` (new) | First replace refused; the second applies its price, last event `REPLACE` |
| AC-6 | unit | `EventOrderArchitectureTest#productionClassesComply` and one `reports…` test per fixture (new) | The rule passes on oms-core and reports each bad fixture, naming P-08. `findsEventIdUsedAsOrder` and `allowsOtherUses` check single query texts |

`PendingRequestResolverTest` is adapted: its events carry a version, and it checks that the version is passed on.

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No contract involved |
| P-02 | Specification before code, generated models only | n/a | No API or message changes |
| P-03 | Never edit generated code | comply | No generated code touched |
| P-04 | Contracts evolve compatibly | n/a | No contract changes |
| P-05 | Every state change is recorded in the event log | comply | Appending is unchanged; the decision now reads that log by version |
| P-06 | Kafka only through the transactional outbox | comply | Publishing is unchanged |
| P-07 | Schema changes through new Liquibase changesets | n/a | No schema change |
| P-08 | Concurrency and idempotency are explicit | comply | The decision uses versions under the root lock; the new rule keeps event ids out of such decisions |
| P-09 | Commands and queries stay separate | comply | Only the command path changes |
| P-10 | State transitions go through the state machine and task pipeline | comply | `PendingRequestResolver` stays the one listed exception and still checks the transition |
| P-11 | Layering and conventions | comply | Query in the repository, decision in the service |
| P-12 | Jackson 3 only | n/a | No JSON handling |
| P-13 | Errors and validation follow the framework specs | n/a | No new errors or validation |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | See Test Strategy; AC-1 and AC-6 fail first |
| P-15 | Observability | comply | The existing debug line of the resolver stays; no new flow |
| P-16 | Security | n/a | No input, secret or access rule involved |
| P-17 | Simplicity and dependencies | comply | One query changed, one removed, no new dependency |
| P-18 | Modules build standalone | comply | Only oms-core code changes |
| P-19 | Documentation follows behaviour | comply | See below |

## Knowledge Base Updates

- `domain/concepts/order-tree.md`, *Replacing a client order*: which refusals count (after the latest request, by
  version of the client order), and why event ids are not used. New test class in `sources`.
- `capabilities/non-functional-requirements/NFR-011-…`: add `ClientReplaceTwoInstanceIntegrationTest` to *How it is
  verified* and to `sources`.
- `delivery/testing.md`, *Architecture tests*: the new rule for P-08 (added after the acceptance review).

Outside the knowledge base: the *Check* line of P-08 in `specs/policies/architecture-policies.md` names
`EventOrderArchitectureTest`, as SPEC-0109 did for the other rules.
