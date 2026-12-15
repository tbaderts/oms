# Proposal — SPEC-0127: Render stacked dialogs through a portal

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

SPEC-0125 lets an order's detail open an execution's detail over it (Executions tab → row). The
execution's dialog, `DetailModal`, is rendered by `OrderExecutions` inside the order dialog's own
DOM, within `.detail-modal`.

Its overlay is `position: fixed`. That works today, because the only transform on `.detail-modal`
is the 0.2 s `slideDown` animation, which does not persist. But CSS makes any ancestor with a
`transform`, `filter`, `perspective` or `contain` the containing block of a fixed element. One such
style on the order dialog, a likely future change such as a persistent transform or a backdrop
filter, would trap the execution's overlay inside the order dialog. It would be clipped and
mis-positioned, and nothing would catch it: the jsdom tests do not lay out.

The SPEC-0125 reviewer raised this (finding 6), and the goal asks that stacked dialogs not depend on
the parent dialog's styles, with proof.

## What Changes

- **Where the dialog goes in the page.** A dialog opened from inside another dialog (today: an
  execution's detail from an order's Executions tab) is no longer placed inside the parent dialog's
  DOM. It is rendered outside it, so no style of the parent dialog can affect its overlay.
- **What the user sees does not change:**
  - the execution's detail covers the order's;
  - Escape and Close close the top dialog first, and focus returns into the order's detail;
  - a click on the execution's backdrop closes only the execution's detail.
- **Hidden views keep working.** Views are kept mounted while hidden (SPEC-0056). A dialog left open
  in a view the user switched away from stays hidden with that view, and ignores Escape, as today.
  It must not show over another tab.

## Scope

### In scope

- `DetailModal` placement for stacked dialogs (the execution's detail over the order's), and any
  `DetailModal` the same mechanism covers.
- Tests that prove the placement and that the behaviour is unchanged.

### Out of scope

- **The filter builder, column selector and authorization dialogs.** They never open over another
  dialog.
- **Restyling the dialogs** or adding a transform. This ticket only makes such a change safe.
- **A browser (Playwright) layout test.** The proof is structural: a style can only affect its own
  descendants, so a dialog outside the parent's DOM cannot be trapped by it.

## Acceptance Criteria

- **AC-1** — Given an order's detail with an execution's detail opened from its Executions tab,
  when both are open, then the execution's dialog (its `.modal-overlay`) is not inside the order's
  dialog element (`.detail-modal`) or the order's overlay. It is inside the same view as the
  order's detail.
- **AC-2** — Given the stacked dialogs of AC-1, when the user presses Escape once, then only the
  execution's detail closes, focus is back inside the order's detail, and the Executions tab is
  still selected. A second Escape closes the order's detail.
- **AC-3** — Given the stacked dialogs, when the user clicks the execution's backdrop, then only the
  execution's detail closes. When the user clicks inside the execution's dialog, then neither
  closes.
- **AC-4** — Given the stacked dialogs open in the Orders view, when the user switches to another
  tab, then neither dialog is visible there, and Escape does not close them. When the user switches
  back, then both are shown again.
- **AC-5** — Given a `DetailModal` opened from a blotter row (a single dialog), when it opens and
  closes, then it behaves as before: focus, Escape, Close and the backdrop.
- **AC-6** — Given the existing oms-ui tests (DetailModal, OrderExecutions, the blotters, the app
  shell, the keyboard hook and the grid modules check), when the suite runs, then they all pass.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-ui; oms-knowledge-base for the docs |
| Contracts (OpenAPI / Avro) | none |
| Data (tables, migrations) | none |
| Events / Kafka topics | none |
| Consumers (oms-ui, downstream) | oms-ui only; no visible change |
| Knowledge base | `ui/admin-ui.md`: the Executions tab and the keyboard section say how stacked dialogs are placed |

## Open Questions

- [resolved] Should every dialog move out (to `document.body`), or only stacked ones? → assumption:
  keep each dialog inside its own view, because views are kept mounted while hidden and a dialog on
  `document.body` would show over other tabs. The design picks the mechanism, for example a
  per-view dialog host.
- [resolved] Is a browser layout test needed as proof? → assumption: no. The structural proof
  (AC-1) is exact, because CSS containing blocks come only from ancestors. The cost of a Playwright
  fixture is not justified.
