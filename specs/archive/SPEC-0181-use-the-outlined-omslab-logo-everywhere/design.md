# Design — SPEC-0181: Use the outlined OMSLab logo everywhere

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

SPEC-0179 drew the logo in five files. Each has the same two flask paths (the glass and the contents)
and the name as a `<text>` element, except the favicon, which has no name:

| File | Drawing today |
|---|---|
| `oms-ui/frontend/src/components/OmsLabLogo.tsx` | view box 232 × 64, text at 38 units; shown by `App.tsx` at 168 × 42 px |
| `oms-ui/frontend/public/favicon.svg` | the same flask on `#0e1318` |
| `.github/readme/omslab-banner.svg` | 1200 × 240, flask at scale 3, name as text of size 60, on `#0e1318` |
| `.github/readme/omslab-logo-dark.svg`, `omslab-logo-light.svg` | view box 232 × 64, no background |

Checks that know the drawing:

- `tools/docs-check/test/repo.test.mjs`, "the logo is the same drawing everywhere": compares the flask
  paths of all five files, so the favicon cannot differ today.
- `oms-ui/src/test/java/org/omslab/ui/StaticFrontendTest.java`, `theTabIsOmsLab`: the served favicon
  holds the three-step flask.
- `OmsLabLogo.test.tsx`: reads the `<text>` element. `App.test.jsx`: the header holds the image
  "OMSLab logo". `theme/styleRules.test.ts`: no colour values in TSX.

The new drawings are in `omslab-brand` next to this checkout. The lettering is two paths, "OMS" and
"Lab", in a view box of 237 × 64. The header is 56 px high (`App.scss`, `.oms-header`).

Read: `oms-knowledge-base/ui/design-system.md`, `ui/admin-ui.md`.

## Approach

Every file with the name uses the **same two path strings**, taken from `logo-dark.svg`, and places them
with `transform`. A test can then compare them as text.

| File | Change |
|---|---|
| `omslab-logo-dark.svg`, `omslab-logo-light.svg` | view box 237 × 64; the two letter paths replace the text, "Lab" in the file's green |
| `omslab-banner.svg` | the letter paths in `<g transform="translate(130.8 20) scale(1.6)">` replace the name's text; the baseline stays at y = 92 and the left edge lines up with the tagline. All else is unchanged |
| `OmsLabLogo.tsx` | view box 237 × 64 and matching default width; "OMS" takes `color`, "Lab" `omsTokens.accent` |
| `App.tsx` | the logo is 156 × 42 px instead of 168 × 42; 42 px high as today, with the width that fits the view box |
| `favicon.svg` | the simplified flask: glass 7 units wide instead of 5, two steps, corner radius 14 |
| `.github/readme/omslab-avatar.svg` (new) | 1024 × 1024, the three-step flask on `#0e1318` |
| `.github/readme/omslab-link-preview.svg` (new) | 1280 × 640 on `#0e1318`: flask, letter paths in `translate(282.4 161.5) scale(3.3)`, and the tagline as one outlined path |

The simplified flask:

```svg
<path d="M22 7H42M26 8V20A20 20 0 1 0 38 20V8" stroke-width="7" …/>
<path d="M17.5 44H32V34H46.5A15.6 15.6 0 0 1 17.5 44Z" …/>
```

All seven files were drafted this way and rendered in Chromium before this design was written. Nothing
is cut off, and the five SVGs with a background pass the SVG rules of `docs-check`.

At the end, the avatar and the link preview are exported as PNG at 1024 × 1024 and 1280 × 640 and handed
to the maintainer, outside the repository. The PNGs drawn on 2026-12-28 have a white strip at the bottom,
so the size and the last row of pixels of the new ones are checked.

## Contract Changes

None — no API or message is involved.

## Data & Persistence

None — nothing is stored.

## Events & Messaging

None — no event or message is involved.

## Domain, State & Orchestration

None — only drawings change.

## Alternatives & Decisions

- **D1 — One pair of letter paths, placed with `transform`.** The brand folder's link preview has its own
  outlines with absolute coordinates. They are the same letters with slightly tighter spacing. Rejected:
  copying them, because AC-1 could then only be checked by comparing shapes with a tolerance.
- **D2 — The contents keep the steps of SPEC-0179** (`M20.46 46H26V40H37V34…`). The brand folder's flask
  has the same glass, but its steps sit up to 1.5 units differently (`M20.46 46H27.5V39.5H36.5V33…`).
  The proposal puts the flask itself out of scope, and AC-4 needs one drawing. Rejected: taking over the
  other steps, which nobody would notice at the sizes used and which changes a drawing already in use.
- **D3 — The light colour stays `#f2f5f8`**, not the brand folder's `#f4fbf6`, for the same reason as the
  background: the admin tool and the other README images use it. The link preview's tagline takes the
  banner's `#d5dce4`.
- **D4 — The link preview's tagline is outlined too.** The image is exported once, on some computer, and
  text would take that computer's font. It makes the file 41 kB; no page loads it. The banner's
  other text stays text, as the proposal says.
- **D5 — The paths are repeated in each file and compared by a test**, as in SPEC-0179. Rejected: a
  generator script or a shared SVG symbol. An SVG shown as an image cannot load another file, and seven
  small files do not justify a build step.
- **D6 — No new dependency.** The PNGs are exported with the Playwright that `oms-ui` already has, by a
  script that is not committed.

## Risks & Mitigations

| Risk | Mitigation |
|---|---|
| One copy of the drawing drifts from the others | `repo.test.mjs` compares the path strings of all files |
| The name can no longer be read as text | each file keeps an accessible name or title; tested (AC-6) |
| The narrower logo moves the header's layout | the height stays 42 px in a header of 56 px; a screenshot of the built front end is compared with today's |
| Browsers keep the old favicon in their cache | harmless; it changes when the cache expires |

## Test Strategy

Tests are changed first and fail against the present files.

| AC | Level | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | repository check | `tools/docs-check/test/repo.test.mjs` "the name is the same lettering everywhere" (new) | the same two letter paths in the banner, both logo files, the link preview and `OmsLabLogo.tsx`; no `<text>` with the name in any of them |
| AC-2 | unit (front end) | `OmsLabLogo.test.tsx` (changed), `App.test.jsx` "the header shows the OMSLab logo and no other brand", `theme/styleRules.test.ts` | one image "OMSLab logo"; the glass and "OMS" take the given colour, `currentColor` by default; the contents and "Lab" the accent token; no colour values in TSX |
| AC-3 | unit (front end) | `App.test.jsx` "the logo fits the header" (new) | `.oms-header` is still 56 px in `App.scss`; the logo's height is below that; width to height matches the view box within 1 %. In addition a screenshot of the built front end at the verify stage |
| AC-4 | web (served jar), repository check | `StaticFrontendTest#theTabIsOmsLab` (changed), `repo.test.mjs` "the flask is the same drawing everywhere" (changed) | the served favicon holds the two paths of the simplified flask and no other; the other six files hold the three-step flask |
| AC-5 | repository check | `repo.test.mjs` "the logo files are complete and load nothing" (new) | the first `<rect>` of the banner, avatar, link preview and favicon covers the view box and is `#0e1318` |
| AC-6 | repository check | the same test | each of the six SVG files is well-formed and has a title with "OMSLab"; no `href`, `src`, `url(`, `@import`, `<image>`, `<script>`, `<style>` or `<foreignObject>`. The component's name is covered by AC-2 |
| AC-7 | repository check | the same test | avatar: width = height, and a square view box; link preview: 1280 × 640 |

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | no contract changes |
| P-02 | Specification before code, generated models only | n/a | no API or message changes |
| P-03 | Never edit generated code | comply | only sources are edited; the served front end comes from the build |
| P-04 | Contracts evolve compatibly | n/a | no contract changes |
| P-05 | Every state change is recorded in the event log | n/a | no order state is touched |
| P-06 | Kafka only through the transactional outbox | n/a | no messaging |
| P-07 | Schema changes through new Liquibase changesets | n/a | no schema change |
| P-08 | Concurrency and idempotency are explicit | n/a | static drawings only |
| P-09 | Commands and queries stay separate | n/a | no command or query |
| P-10 | State transitions go through the state machine and task pipeline | n/a | no state transition |
| P-11 | Layering and conventions | comply | the existing logo component is changed in place, with colours from the tokens |
| P-12 | Jackson 3 only | n/a | no JSON handling |
| P-13 | Errors and validation follow the framework specs | n/a | no error or input handling |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | every AC has an automated test, changed before the files |
| P-15 | Observability | n/a | nothing runs that could be observed |
| P-16 | Security | comply | the SVGs hold no script and load nothing from outside, which a test checks |
| P-17 | Simplicity and dependencies | comply | no dependency, no build step, no font file (D5, D6) |
| P-18 | Modules build standalone | comply | `oms-ui` passes its own `./gradlew check` |
| P-19 | Documentation follows behaviour | comply | pages below |

## Knowledge Base Updates

- `ui/design-system.md`: the logo's lettering is outlined and which parts take which colour; the files,
  with the avatar and the link preview; the favicon's simplified flask; where the letters come from
  (Outfit, SIL Open Font License); the test that compares them. The note on `fontSize="38"` goes.
- `ui/admin-ui.md`: the header table's row for the logo.
- `log.md`: an entry under the day of the change.
