# Design — SPEC-0127: Render stacked dialogs through a portal

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

Paths are relative to `oms-ui/frontend/src/`.

**The dialog.**
- `components/DetailModal.tsx` renders
  `<div className="modal-overlay" onClick={onClose}><div className="detail-modal" ref={dialogRef}
  role="dialog" onClick={stopPropagation}>…`.
- The overlay is `position: fixed; inset: 0; z-index: 1000`, and `.detail-modal` has the
  `slideDown` animation (`components/DetailModal.scss`). All modal classes are global, not scoped
  under a parent, so a dialog looks the same wherever it sits in the DOM.

**Where dialogs are rendered.**
- Single dialogs: `Blotter.tsx` and `StreamingBlotter.tsx` render the row's `DetailModal` inside the
  blotter's own DOM, which sits in its view wrapper `.blotter-view` (`App.tsx`).
- Views are kept mounted while hidden with the `hidden` attribute (SPEC-0056). `useDialog` and
  `useShortcuts` treat an element inside `[hidden]` as not shown (`hooks/useKeyboard.ts#isShown`).
- **The stacked case:** `OrderExecutions.tsx` (SPEC-0125) renders `<DetailModal … "Execution
  details">` in the order dialog's Executions tab panel. Its overlay is therefore a descendant of
  the order's `.detail-modal`. Any `transform`, `filter`, `perspective` or `contain` there would
  become its containing block. This is the case to fix.
- Escape follows `useDialog`'s stack of open dialogs, so only the top one closes (SPEC-0125). Focus
  returns to the element that had it when a dialog opened.
- React synthetic events bubble along the React tree, portals included.

**Tests.** `DetailModal.test.tsx` already stubs `ag-grid-react`, capturing its props, and mocks
`OMSApiService`. The SPEC-0125 tests there open an execution from the Executions tab with
`mockGridProps.onRowClicked`.

## Approach

**A dialog opened inside another `DetailModal` renders next to its parent's overlay, through a
portal.**

1. A new context in `DetailModal.tsx`, `DialogLayerContext`, of type `HTMLElement | null` and
   default `null`. Each `DetailModal`:
   - keeps a ref to its own overlay element;
   - after mounting, sets the state `layer` to `overlayRef.current.parentElement`, the element its
     overlay sits in;
   - wraps its children in `<DialogLayerContext.Provider value={layer}>`.
2. **Where it renders.** `DetailModal` reads `const parentLayer = useContext(DialogLayerContext)`:
   - when `parentLayer` is set, it is inside another dialog and renders its overlay with
     `createPortal(overlay, parentLayer)`;
   - otherwise it renders in place, as today.
3. **Effect on the stacked case:**
   - **Placement.** The execution's overlay becomes a later sibling of the order's overlay, in the
     same parent element. That element is inside the same view, so `hidden` still applies (AC-4).
   - **Stacking.** Both overlays have `z-index: 1000` in the same stacking context, and the later
     one paints on top.
   - **Styles.** Nothing of the order dialog is an ancestor of the execution's overlay, so its
     styles cannot contain or clip it (AC-1).
   - **Clicks.** React events still bubble along the React tree. A backdrop click calls the
     execution's `onClose`, then reaches the order's `.detail-modal` `onClick` and stops there.
     The order's backdrop handler is never reached (AC-3), as today.
   - **Keyboard and focus.** Escape and focus are unchanged: the `useDialog` stack and focus
     restore don't depend on DOM placement (AC-2).
4. **Single dialogs** have no parent layer, so they render exactly as before (AC-5).
5. **Deeper stacks.** A third level would find the execution's layer, the same parent element, and
   render as the next sibling. No code is needed for that.

```mermaid
flowchart LR
  subgraph view[".blotter-view (hidden when its tab is not shown)"]
    subgraph blotter["Blotter DOM"]
      O1[".modal-overlay (order)"] --> D1[".detail-modal (order)"]
      O2[".modal-overlay (execution) — portal, sibling"] --> D2[".detail-modal (execution)"]
    end
  end
```

| What Changes (proposal) | Where |
|---|---|
| A stacked dialog is outside the parent dialog's DOM, in the same view | `DetailModal.tsx` (`DialogLayerContext`, `createPortal`) |
| Escape, focus and backdrop behave as before | unchanged `useDialog`; React's event bubbling through portals |
| A hidden view hides its dialogs | the layer is inside the view (no move to `document.body`) |

## Contract Changes

None. This is UI rendering only.

## Data & Persistence

None.

## Events & Messaging

None.

## Domain, State & Orchestration

None. Dialog state is unchanged; only where in the DOM a nested dialog's overlay sits changes.

## Alternatives & Decisions

- **The nested dialog goes next to its parent's overlay, not to `document.body`.**
  - *Rejected:* `document.body`. Views stay mounted while hidden, so a dialog there would show over
    other tabs, and `useDialog` would treat it as shown and let it take Escape.
- **A context set by the parent dialog, not a dialog host per view.**
  - *Rejected:* a `DialogHost` per view in `App.tsx`, with every `DetailModal` portalling into it.
    That moves single dialogs too, touches the app shell and every view, and adds a render before
    the host exists.
  - *Chosen:* the context changes only the stacked case and needs no change outside
    `DetailModal.tsx`.
- **Proof by DOM structure, not a browser layout test** (proposal resolved question 2). A CSS
  containing block can only come from an ancestor, so "not a descendant of the parent dialog" is
  the exact property.
- **Dependencies:** none new. `createPortal` is part of `react-dom`.

## Risks & Mitigations

- **The layer is set after the parent mounts**, in an effect. A nested dialog opens only on a user
  action, after the parent is on screen. If one were rendered in the parent's first render, it
  would render in place once and then move when the layer arrives. That is harmless, and does not
  happen today.
- **Event order through the portal.** AC-3's tests click the real overlay and dialog elements and
  check which `onClose` ran.
- **jsdom has no layout.** The structural test (AC-1) proves placement, not pixels. Stacking order
  follows from equal z-index in DOM order. The KB notes the rule.

## Test Strategy

| AC | Level | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | unit (RTL) | `DetailModal.test.tsx` › "an execution's detail opened from an order renders outside the order's dialog, in the same view" | the execution overlay is not inside the order's `.detail-modal` or overlay; its parent element is the order overlay's parent, inside the test's view element |
| AC-2 | unit (RTL) | `DetailModal.test.tsx` › "Escape closes the execution detail first, then the order detail" (SPEC-0125, extended) | after the first Escape: only "Order details" left, Executions tab selected, `document.activeElement` inside the order dialog; the second Escape calls its onClose |
| AC-3 | unit (RTL) | `DetailModal.test.tsx` › "a click on the execution's backdrop closes only it; a click inside closes nothing" | clicking the execution's `.modal-overlay` removes only "Execution details"; clicking inside its dialog removes neither; the order's onClose is not called |
| AC-4 | unit (RTL) | `DetailModal.test.tsx` › "stacked dialogs in a hidden view stay hidden and ignore Escape" | the harness sets `hidden` on the view: both dialogs not visible; Escape closes nothing; removing `hidden` shows both again |
| AC-5 | unit (RTL) | `DetailModal.test.tsx` › "a single detail renders in place" and the existing `Blotter.test.tsx` and `StreamingBlotter.test.tsx` modal tests | the overlay's parent is the container it was rendered into; existing focus, Escape, Close and backdrop tests pass unchanged |
| AC-6 | unit (whole suite) | `npm test`, `npm run lint`, `gradlew check` (the oms-ui verify) | all pass |

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | no contract |
| P-02 | Specification before code, generated models only | comply | proposal and design first |
| P-03 | Never edit generated code | comply | none touched |
| P-04 | Contracts evolve compatibly | n/a | no contract |
| P-05 | Every state change is recorded in the event log | n/a | UI only |
| P-06 | Kafka only through the transactional outbox | n/a | no messaging |
| P-07 | Schema changes through new Liquibase changesets | n/a | no database |
| P-08 | Concurrency and idempotency are explicit | n/a | no commands |
| P-09 | Commands and queries stay separate | n/a | no API |
| P-10 | State transitions go through the state machine and task pipeline | n/a | no state |
| P-11 | Layering and conventions | comply | the change stays in the dialog component; the hooks and views are untouched |
| P-12 | Jackson 3 only | n/a | frontend only |
| P-13 | Errors and validation follow the framework specs | n/a | no error paths |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | each AC has a named test (table), written failing first where the behaviour is new (AC-1) |
| P-15 | Observability | n/a | UI only |
| P-16 | Security | n/a | no data or access change |
| P-17 | Simplicity and dependencies | comply | one context and one portal in one component; no dependency |
| P-18 | Modules build standalone | comply | oms-ui only |
| P-19 | Documentation follows behaviour | comply | `ui/admin-ui.md` |

## Knowledge Base Updates

- `ui/admin-ui.md`:
  - the Executions tab section: the execution's detail renders next to the order's dialog (a
    portal), not inside it, so the order dialog's styles cannot trap it;
  - §7 keyboard: how stacked dialogs are placed, and that they stay in their view.
