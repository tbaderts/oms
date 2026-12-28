# Proposal — SPEC-0175: Filter a field on several values

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

A trader cannot filter a field on several values. The most common case is the list of working orders:
state is NEW, UNACK or LIVE.

- **Today's attempt fails silently.** Two state rules are combined with AND. No order has two states, so
  the live stream sends nothing, while the snapshot applies only one of the rules. The trader sees a
  few rows that never change.
- **The way around it is poor**: one state at a time, or no filter and sorting by state.
- **The query API has no such filter either.** Its contract says enum fields support only equality.

SPEC-0170 makes two state rules mean the same everywhere: no rows. That is consistent but does not
help the trader. This ticket gives the list they want.

Related pages: [Query Engine](../../../oms-knowledge-base/framework/query-engine.md),
[Admin UI](../../../oms-knowledge-base/ui/admin-ui.md), "Filter Builder".

## What Changes

- **The Filter Builder offers "One of" for enum fields**, with the field's values to tick. It applies
  when at least one value is ticked.
- **History, the snapshot and the live stream apply it the same way**: a row matches when its value is
  one of the ticked ones. Other rules still have to match as well.
- **The query API accepts `<field>__in=A,B,C`** for enum fields, in both searches (additive).
- **The stream's filter gets the operator "one of"** (additive), and the metamodel lists the operation
  for enum fields.
- **The filter is saved and restored** like any other.

## Scope

### In scope

- The enum fields the searches can filter on: `side`, `ordType`, `state` and `cancelState` of orders,
  `status` of executions.
- Filter Builder, saved filters, query API, snapshot, live stream, metamodel.

### Out of scope

- **Several values for text or numbers**, such as a list of symbols. The operator can be extended later.
- **"Not one of"**, and OR between different fields.
- **A ready-made "working orders" button.** With the saved filter it is one selection.
- **`timeInForce`**, which the order search cannot filter on today.

## Acceptance Criteria

- **AC-1** — Given orders in each state, when the search is called with `state__in=NEW,UNACK,LIVE`, then
  it returns exactly the orders in these three states, `totalElements` counts them, and other filters
  and the account entitlement still apply.
- **AC-2** — Given executions that are applied, busted and corrected, when the execution search is called
  with `status__in=BUSTED,CORRECTED`, then it returns exactly those two kinds.
- **AC-3** — Given the shared set of filter cases of SPEC-0170 extended with "one of" (one value, several
  values, every value, a field without a value), when it runs against the search and the live filter,
  then both give the expected answer for every case.
- **AC-4** — Given a live blotter with state one of NEW, UNACK, LIVE, when an order goes from NEW to
  UNACK to LIVE, then its row stays and is updated; when the order is filled, then the row leaves.
- **AC-5** — Given the Filter Builder, when an enum field is chosen, then "One of" is offered with the
  field's values, and it is not offered for text, number and date fields; when no value is ticked, then
  Apply leaves the rule out.
- **AC-6** — Given an applied "One of" filter, when the page is reloaded or the user switches between
  Live and History, then the same values are ticked and the same rows are shown.
- **AC-7** — Given a list with an unknown value, when it is sent to the stream, then the subscription is
  refused and the error names the value; when it is sent to the search, then the unknown value matches
  no row and the known ones still apply, so a list of unknown values only returns nothing.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-contracts, oms-core, oms-streaming-service, oms-ui, oms-knowledge-base |
| Contracts (OpenAPI / Avro) | `oms-query-api.yml`: `__in` for enum fields in both searches (additive). Avro: none |
| Data (tables, migrations) | None |
| Events / Kafka topics | None |
| Consumers (oms-ui, downstream) | oms-ui uses it. Existing clients are not affected. Deploy oms-core before oms-ui |
| Knowledge base | FR-025, `framework/query-engine.md`, `domain/interfaces/query-api.md`, `ui/admin-ui.md` |

## Open Questions

- [resolved] Which tickets must be done first? → SPEC-0170 (one meaning, shared cases, refusal),
  SPEC-0171 (complete saved filters) and SPEC-0169 (rows that leave, for AC-4).
- [resolved] Are two "Equals" rules on one field turned into "One of"? → no. Rules are combined with AND
  everywhere; guessing would make one field behave differently.
- [resolved] Does the search refuse an unknown value in the list? → assumption: no, it matches nothing,
  as an unknown status does in the execution search. Ignoring the filter would return every order.
