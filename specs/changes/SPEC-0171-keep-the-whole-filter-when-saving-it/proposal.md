# Proposal — SPEC-0171: Keep the whole filter when saving it

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

A blotter filter does not come back as it was applied, neither after a page reload nor when switching
between Live and History.

- **A range loses its upper bound.** `filterUtils` saves only field, operator and value. A Between
  comes back with its lower bound alone. Until SPEC-0170 the search ignores such a condition, so the
  blotter shows unfiltered rows while the toolbar still counts one filter.
- **Rules disappear.** The saved form is a map keyed by field and operator, so two rules with the same
  field and operator collapse into one.
- **A change goes unnoticed.** The other blotter compares the saved form. When only the upper bound
  changed, it sees no difference and keeps the old filter.
- **The Filter Builder mixes up rules.** Removing a rule and adding one gives two rules the same id, so
  editing one edits both.
- **A date rule reopens empty.** The rule holds an instant in UTC; the date input expects a local time.

A trader who reloads the page believes the filter is still on. If nothing is done, the blotter goes on
showing rows the filter excludes.

Related page: [Admin UI](../../../oms-knowledge-base/ui/admin-ui.md), "State Persistence" and "Filter Builder".

## What Changes

- **The saved filter is complete**: every rule, in order, with both bounds.
- **Live and History notice every change**, including one of the upper bound only, and still do not
  reload when nothing changed.
- **Filters saved before this ticket still load.** What the old form did not keep cannot come back: an
  old Between loads with its lower bound only, and the Filter Builder shows the empty upper bound.
- **Rules in the Filter Builder are independent**, whatever was removed and added before.
- **A reopened date rule shows its date and time** in local time. Applying it unchanged changes nothing.

## Scope

### In scope

- The saved form of the filters, its reading and writing, and the comparison, in both blotters.
- The two Filter Builder faults.

### Out of scope

- **What a condition means, and sending one-sided ranges:** SPEC-0170, which comes first.
- **Rules with several values:** SPEC-0175. The saved form must be able to hold them later.
- **Columns, sort and page size** in the saved state. They come back correctly.
- **Saving on the server or named filters.** The state stays in the browser, per domain object.

## Acceptance Criteria

- **AC-1** — Given a filter with every operator the Filter Builder offers, a range with both bounds, a
  range with one bound and a Today rule, when it is applied and the page is reloaded, then both
  blotters have the same rules in the same order with the same values, and send the same query as before.
- **AC-2** — Given two rules with the same field and operator, when the filter is applied and restored,
  then both rules are there.
- **AC-3** — Given the Live and the History blotter with the same range, when only the upper bound is
  changed in one and the other is shown, then the other has the new bound and loads its rows once; when
  it is shown again without a change, then it does not load again.
- **AC-4** — Given filters saved in the old form, when the page is loaded, then every old condition is
  restored with its field, operator and value, and the next save writes the new form.
- **AC-5** — Given saved state that is damaged or has an unknown form, when the page is loaded, then the
  blotter opens with no filter and no error, and its saved columns are kept if they can be read.
- **AC-6** — Given three rules in the Filter Builder, when the second is removed, a new one is added and
  edited, then only the new rule changes.
- **AC-7** — Given an applied date rule, when the Filter Builder is reopened, then the input shows the
  local date and time that was entered, and Apply without a change gives the same filter, also for a
  time next to a change to daylight saving time.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-ui, oms-knowledge-base |
| Contracts (OpenAPI / Avro) | None |
| Data (tables, migrations) | None in the database. The filter part of the state in the browser's local storage gets a new form; the old form is still read |
| Events / Kafka topics | None |
| Consumers (oms-ui, downstream) | Traders keep their saved filters. A browser that goes back to an older oms-ui version may lose its saved filter, not its columns |
| Knowledge base | `ui/admin-ui.md` (state persistence, Filter Builder), FR-031 |

## Open Questions

- [resolved] What becomes of an old saved Between, whose upper bound is gone? → assumption: it loads
  with the lower bound and an empty upper bound, visible in the Filter Builder. Dropping it would show
  more rows without a trace.
- [resolved] Is the old form still written, for a return to an older version? → assumption: no. Reading
  it is enough, and the filter is quick to set again.
