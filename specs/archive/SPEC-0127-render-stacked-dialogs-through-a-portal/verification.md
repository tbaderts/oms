# Verification — SPEC-0127: Render stacked dialogs through a portal

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

Tests are under `oms-ui/frontend/src/` and ran in the latest `spec verify`
(`evidence/oms-ui-1.log`: 56 files, 451 tests, 0 failed; `DetailModal.test.tsx` 14 tests,
`Blotter.test.tsx` 24, `StreamingBlotter.test.tsx` 43). Lint (`evidence/oms-ui-2.log`) found
0 errors.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | The execution's dialog is outside the order's dialog and overlay, in the same view | `DetailModal.test.tsx` › "an execution's detail opened from an order renders outside the order's dialog, in the same view". It checks: not inside `.detail-modal` or the order's overlay; the same parent element; inside the view; later in document order. It failed before the change and passes after (tasks.md T-1) | PASS |
| AC-2 | The first Escape closes only the execution, focus is back in the order and the Executions tab stays selected; the second closes the order | `DetailModal.test.tsx` › "Escape closes the execution detail first, then the order detail" (SPEC-0125, extended with the focus assertion) | PASS |
| AC-3 | A backdrop click closes only the execution; a click inside closes nothing | `DetailModal.test.tsx` › "a click on the execution's backdrop closes only it; a click inside closes nothing" | PASS |
| AC-4 | In a hidden view: both dialogs hidden, Escape closes nothing, both shown again | `DetailModal.test.tsx` › "stacked dialogs in a hidden view stay hidden and ignore Escape" | PASS |
| AC-5 | A single dialog behaves as before | `DetailModal.test.tsx` › "a single detail renders in place, takes focus and closes on its backdrop only" (the overlay's parent is the container, focus is inside the dialog, a click inside does not close, a backdrop click does), plus the unchanged modal tests in `Blotter.test.tsx`, `StreamingBlotter.test.tsx` and the SPEC-0058, SPEC-0059 and SPEC-0074 `DetailModal` tests | PASS |
| AC-6 | Existing tests pass | the whole suite (`evidence/oms-ui-1.log`), lint (`oms-ui-2.log`) and `gradlew check` (`oms-ui-3.log`) | PASS |

## Goal Assessment

The goal asks that stacked dialogs' visual stacking cannot be broken by the parent dialog's styles,
with proof. The execution's detail now renders next to the order's dialog, not inside it.
- **Why it can't be trapped.** A CSS containing block (transform, filter, perspective, contain) can
  only come from an ancestor, and no element of the order's dialog is an ancestor of the execution's
  overlay. The AC-1 test proves that structure.
- **Nothing else changed.** Escape, focus, backdrop clicks and hidden views behave as before, each
  proven by a test.
- **Single dialogs** are untouched: they render in place.

**Not checked:** no browser layout test, by decision (proposal); jsdom proves the structure, not
pixels.

## Policy Review

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | no contract |
| P-02 | Specification before code, generated models only | PASS | proposal and design first |
| P-03 | Never edit generated code | PASS | none touched |
| P-04 | Contracts evolve compatibly | N/A | no contract |
| P-05 | Every state change is recorded in the event log | N/A | UI only |
| P-06 | Kafka only through the transactional outbox | N/A | no messaging |
| P-07 | Schema changes through new Liquibase changesets | N/A | no database |
| P-08 | Concurrency and idempotency are explicit | N/A | no commands |
| P-09 | Commands and queries stay separate | N/A | no API |
| P-10 | State transitions go through the state machine and task pipeline | N/A | no state |
| P-11 | Layering and conventions | PASS | the change stays in `DetailModal.tsx`; hooks and views untouched |
| P-12 | Jackson 3 only | N/A | frontend only |
| P-13 | Errors and validation follow the framework specs | N/A | no error paths |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | the AC-1 test was red first; the behaviour tests pin what must not change |
| P-15 | Observability | N/A | UI only |
| P-16 | Security | N/A | no data or access change |
| P-17 | Simplicity and dependencies | PASS | one context and one portal; `createPortal` is part of react-dom |
| P-18 | Modules build standalone | PASS | oms-ui only |
| P-19 | Documentation follows behaviour | PASS | `ui/admin-ui.md`, the Executions tab and §7; okf-check 0 errors |

## Independent Review

The spec-reviewer agent gave the verdict **MET**: AC-1 to AC-4 and AC-6 PROVEN, AC-5 WEAK, no goal gap,
P-14 and P-19 PASS. Findings, all minor:
1. AC-5 had no test for a single dialog's backdrop click or focus. **Fixed:** the AC-5 test now
   checks focus, a click inside and a backdrop click; verify re-ran (451 tests pass).
2. The execution dialog now inherits text styles from the Blotter root, not from
   `.order-executions`, as the order's dialog and an execution opened from the Executions blotter
   already do. Not covered by jsdom; recorded as a follow-up (a manual look).
3. If React appended a new last child to the Blotter root while a stacked dialog was open, it would
   paint above the execution's overlay. That can't happen today: the overlays cover the triggers and
   the shortcuts are off while a modal is shown. No action; recorded as a follow-up note.
4. verification.md was unfilled at review time. **Fixed:** this document.

## Automated Evidence

`evidence/last-run.json`, run 2026-12-15T07:01Z, result **pass**, modules oms-ui and
oms-knowledge-base.

| Module | Command | Exit code |
|---|---|---|
| oms-ui | `npm test` | 0 (56 files, 451 tests) |
| oms-ui | `npm run lint` | 0 (0 errors, 8 warnings) |
| oms-ui | `gradlew check` | 0 |
| oms-knowledge-base | okf-check, its tests, check-kb-refs, docs-check, its tests | 0 each |

The policy check passed.

## Follow-ups

- A manual look at a stacked execution dialog in the browser to confirm its font and colour match
  the order's dialog (review finding 2).
- If deeper stacks or new late-mounting children of a blotter root appear, revisit the portal target
  (review finding 3).

## Verdict

Verdict: GOAL MET
