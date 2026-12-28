# Design — SPEC-0179: Brand the project as OMSLab

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

- **The header logo** is `oms-ui/frontend/src/components/AcmeLogo.tsx`, an inline SVG with the name as text. `App.tsx` renders it at 168 × 42 with
  `currentColor`; its line takes `omsTokens.accent`. `AcmeLogo.test.tsx` checks both (SPEC-0060).
- **The footer** is one line in `App.tsx`, checked by `App.footer.test.tsx`. **Title, description and favicon** are in `index.html` and
  `public/favicon.svg`. Vite copies both into the build, Gradle packs the build into the jar, and `StaticFrontendTest` reads what the jar serves.
- **Style rules:** `styleRules.test.ts` allows no colour value outside the tokens, also in SVG attributes. The admin tool has one theme, a dark one.
- **README:** `tools/docs-check` checks its links, images and SVGs. `test/repo.test.mjs` holds the checks on the real repository.
- **The drawing** is the flask of the brand proposal that the maintainer chose from ("Partial fill").

## Approach

**1. One drawing.** Two paths in a 64 × 64 box, the same in every file:

```xml
<path d="M23 8H41M26 8V20.97A19 19 0 1 0 38 20.97V8" fill="none" stroke="…" stroke-width="5" stroke-linecap="round" stroke-linejoin="round"/>
<path d="M20.46 46H26V40H37V34H44.54A13.5 13.5 0 0 1 20.46 46Z" fill="…"/>
```

The first is the glass, the second the contents that rise in steps. The proposal's drawing cut the contents with a `clipPath`. Here the cut is part of
the path, so the logo needs no element id, which would clash when it is on a page twice.

| File | Glass and name | Contents | Background |
|---|---|---|---|
| `oms-ui/frontend/src/components/OmsLabLogo.tsx` (replaces `AcmeLogo.tsx`) | `currentColor` | `omsTokens.accent` | none |
| `oms-ui/frontend/public/favicon.svg` (flask only) | `#f2f5f8` | `#22c55e` | `#0e1318`, rounded |
| `.github/readme/omslab-logo-dark.svg` (for dark backgrounds) | `#f2f5f8` | `#22c55e` | none |
| `.github/readme/omslab-logo-light.svg` (for light backgrounds) | `#06140c` | `#15803d` | none |
| `.github/readme/omslab-banner.svg` (replaces `oms-banner.svg`) | `#f2f5f8` | `#22c55e` | `#0e1318`, rounded |

**2. The admin tool.**

- `OmsLabLogo` has the props of `AcmeLogo`, `role="img"` and `aria-label="OMSLab logo"`. It shows the flask and the text "OMSLab". Its size in the
  header stays, so the layout does not move.
- The footer reads `© {year} OMSLab · {appName}`. The heading keeps the configured app name.
- `index.html`: title "OMSLab"; description "OMSLab: an open-source order management system for AI-augmented development".
- The comment in `theme/_tokens.scss` names the OMSLab logo's green. No token changes.

**3. The README.** The banner shows the flask, the name, "An open-source order management system for AI-augmented development", one line on the
architecture and the stack. Its alternative text is "OMSLab: an open-source order management system for AI-augmented development". The Overview begins:

> OMSLab is an open-source order management system for securities trading, and a platform for AI-augmented development: a place to find out what
> frontier models can do on a serious codebase.

The rest of the paragraph stays, with "It" for the system.

**4. The knowledge base.** `index.md` introduces the project by name; the pages on the admin tool and the design system describe the new logo.

## Contract Changes

None — no API and no message is involved.

## Data & Persistence

None — nothing is stored.

## Events & Messaging

None — nothing is published.

## Domain, State & Orchestration

None — no behaviour changes.

## Alternatives & Decisions

- **D1 — The drawing is repeated in five files, and a test compares them.** Rejected: generating the files from one source, which needs a build step
  for something that hardly changes.
- **D2 — The name is text, not outlines.** It uses the reader's sans-serif font, as the banner and the old logo do. Outlines would look the same
  everywhere, but need a font with a licence that allows it, and a tool.
- **D3 — The checks on README and leftovers stand in `tools/docs-check/test/repo.test.mjs`,** which holds this kind of check already and runs in CI.
- **D4 — AC-4 with one theme.** The admin tool has no light theme. The logo holds no colour of its own, so it follows the tokens of any theme. The
  test checks that, and the light version is a file of its own.
- **D5 — The banner's blue goes.** It showed a second brand colour next to the logo's green. The banner now uses the surface colours of the admin tool.
- No new dependency and no build change.

## Risks & Mitigations

- **Browsers keep a favicon for long.** The old one can show for a while after an update; nothing depends on it.
- **A leftover of the old brand** is found by the test of AC-6, which also searches files that are not committed yet.
- **`openwiki/`** names the old logo until its next generated run. It is excluded, as the proposal says.

## Test Strategy

| AC | Level | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | unit (component) | `App.test.jsx` "the header shows the OMSLab logo and no other brand" | the image by role and name; no text or accessible name with the old brand |
| AC-2 | unit (component) | `App.footer.test.tsx` "shows the current year" | the exact text for 2031 |
| AC-3 | integration (the jar's front end) | `StaticFrontendTest#theTabIsOmsLab` | title and description of the served page; the favicon it links to answers 200 as SVG and holds both paths of the flask |
| AC-4 | unit | `OmsLabLogo.test.tsx` (replaces `AcmeLogo.test.tsx`); `styleRules.test.ts` | glass and text take the given or the surrounding colour, the contents the accent token; no colour value in the source |
| AC-5 | repository check | `repo.test.mjs` "the README presents OMSLab"; "the repository passes docs-check" | alternative text, first paragraph; every linked image exists and follows the SVG rules |
| AC-6 | repository check | `repo.test.mjs` "nothing of the old brand is left" | `git grep` over the files named in the AC finds neither name |
| D1 | repository check | `repo.test.mjs` "the logo is the same drawing everywhere" | both paths in all five files |

The changed tests fail before the change. A screenshot of the running header is looked at once, during implementation.

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No contract |
| P-02 | Specification before code, generated models only | n/a | No contract or model |
| P-03 | Never edit generated code | n/a | No generated code; `openwiki/` is not touched |
| P-04 | Contracts evolve compatibly | n/a | No contract |
| P-05 | Every state change is recorded in the event log | n/a | No order state |
| P-06 | Kafka only through the transactional outbox | n/a | Nothing is published |
| P-07 | Schema changes through new Liquibase changesets | n/a | No schema change |
| P-08 | Concurrency and idempotency are explicit | n/a | No concurrent write |
| P-09 | Commands and queries stay separate | n/a | No command or query |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No transition |
| P-11 | Layering and conventions | comply | The logo stays a component of its own, next to the others |
| P-12 | Jackson 3 only | n/a | No JSON code |
| P-13 | Errors and validation follow the framework specs | n/a | No error answer |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Every AC has an automated test, written first |
| P-15 | Observability | n/a | Nothing to observe: static text and images |
| P-16 | Security | comply | No input, no endpoint; the SVG files hold no script and no external link |
| P-17 | Simplicity and dependencies | comply | No dependency; one component replaces another |
| P-18 | Modules build standalone | comply | oms-ui builds alone; the checks across folders stand in docs-check |
| P-19 | Documentation follows behaviour | comply | Three pages and `log.md` in this ticket |

## Knowledge Base Updates

- `index.md`: the project's name in the introduction.
- `ui/admin-ui.md`: header, footer, wireframe and tables. `ui/design-system.md`: the logo's source, its colours and the brand green.
- `log.md`: one entry.
