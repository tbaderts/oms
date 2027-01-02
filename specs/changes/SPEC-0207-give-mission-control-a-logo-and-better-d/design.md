# Design — SPEC-0207: Give Mission Control a logo and better docs

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

- **UI.** `mission-control/src/ui`: `App.tsx` (header, tabs, view switch), five views, three component files. Styling is
  Tailwind 4.2 utility classes; `index.css` is one import, so the colours are Tailwind's slate, sky, emerald, amber and
  rose. `components/charts.tsx` writes ten hex colours. `index.html` names no icon and there is no `public/` folder. The
  server serves `dist/ui` (`src/server/index.ts`).
- **oms-ui.** `oms-ui/frontend/src/theme/_tokens.scss` is the only place its colours and sizes are written; tests check use
  and contrast. Header and tab bar are in `App.scss`, the logo in `components/OmsLabLogo.tsx`.
- **Docs.** `mission-control/README.md` has no image. The other modules keep theirs in `<module>/docs/images/`. Scenario suite,
  faults and `verify:stack` are described in `oms-knowledge-base/delivery/testing.md`, the venue's faults in
  `architecture/context/exchange-simulator.md` §4.5. The README's variable table lacks `MC_AI_MAX_TOKENS`.
- **Checks.** `tools/docs-check/test/repo.test.mjs` compares the OMSLab logo files with each other. It runs in CI and in the
  verification of `oms-knowledge-base`. `mission-control/test/repo/*.test.ts` already reads files outside its module.
- **Closest examples:** SPEC-0179 and SPEC-0181 (OMSLab logo files and their tests), DC-0021 and DC-0022 (logo, banner and logo
  in the app), SPEC-0058 (tokens and their tests).
- **Read:** `ui/design-system.md`, `tools/mission-control.md`, `delivery/testing.md`.

## Approach

A prototype of the UI exists outside the repository. Its screenshots are in `drafts/`:
[New run](drafts/ui-new-run.png), [Runs](drafts/ui-runs.png), [Live](drafts/ui-live.png), with invented figures.

**Logo files**, all in `mission-control/docs/images/`: `banner.svg` (1200 × 240, background `#0e1318`), `logo-dark.svg`,
`logo-light.svg`. Mark 1 of the drafts, which was approved with the proposal. The name is drawn as outlines.

**Illustrations**, same folder, in the style of the other modules (white background, 1200 wide, slate text, the module's
colour; here green):

| File | Shows |
|---|---|
| `mission-control-architecture.svg` | Browser UI, server (API, load run, Kafka reader, oms-core client, AI investigation) and scenario suite; around them oms-core, Keycloak, Kafka and Schema Registry, exchange simulator, Mimir and Loki, the AI provider |
| `load-run-timeline.svg` | One order from its due time to filled: the messages seen, a bar for each of the five figures, and the three OMS checkpoint deltas |
| `scenario-suite.svg` | The five steps of `verify:stack`; a scenario's path through the stack; the three places where a fault is caused, with the faults by name |

**README** in this order: banner, one paragraph, *Purpose*, *Architecture*, *Load runs*, *Scenario suite*, *Fault injection*,
*Stack verification*, *AI investigation*, *Run it*, *Configuration*, *Checks*, *Code layers*, *Reading the numbers*. Each feature
section says what it is for, how to use it, and links to the page with the details. Nothing of today's content is dropped.

**UI**
- `index.css`: a Tailwind `@theme static` block that first removes Tailwind's own colours, type sizes and corners, then defines
  oms-ui's under the same names: `--color-<name>` for `--oms-<name>`, `--text-<name>` for `--oms-font-size-<name>`,
  `--radius-<name>`, `--font-sans` and `--font-mono`. A class such as `bg-slate-900` then produces nothing. Repeated looks become
  component classes: `panel`, `panel-title`, `button` with `button-primary` and `button-danger`, `input`, `data-table`.
- `components/MissionControlLogo.tsx`: the logo, in the surrounding text colour and the accent token.
- `components/StatusBadge.tsx`: the run status in a tone: in progress is info, completed is success, stopped is warning, refused
  and failed are danger.
- `App.tsx`: the header of oms-ui (56 px, logo, divider, "Load runs") and below it the tab bar with the active tab underlined in
  green and marked `aria-current="page"`.
- `charts.tsx`: colours as `var(--color-…)`. Submitted and p50 info, completed accent, p95 warning, p99 danger, histograms violet.
- `index.html`: favicon and theme colour. `public/favicon.svg`: the mark with heavier lines and two steps, readable at 16 pixels.

## Contract Changes

None — no API or message changes.

## Data & Persistence

None — nothing stored changes.

## Events & Messaging

None — no messages change.

## Domain, State & Orchestration

None — only the look and the documentation change.

## Alternatives & Decisions

- **D1: repeat oms-ui's token values in Mission Control, and compare them in a test.** Rejected: importing `_tokens.scss` from
  oms-ui, which would add Sass and break the build of the module alone (P-18); a shared package, out of scope and too much for
  about thirty values. Only the tokens that Mission Control uses are repeated.
- **D2: keep Tailwind.** Rejected: SCSS as in oms-ui, a rewrite of every view and a new dependency for the same look.
- **D3: the tests of the logo files go into `tools/docs-check/test/repo.test.mjs`,** next to those of the OMSLab logo, which
  have the SVG rules at hand. Importing these rules into mission-control's tests would need docs-check's packages there.
- **D4: the theme test builds the UI** into a temporary folder (about 6 s) and reads the CSS. That proves which colours reach the
  browser and that each class used exists, which a search in the sources cannot.
- **D5: "Load runs" next to the logo.** The scenario suite has no view, so the header does not promise it.
- **D6: the tool that outlines the letters is not kept.** It was used once, outside the repository; the files hold the result,
  as with the OMSLab logo. The font is not in the repository.
- **D7, changed during implementation:** the test "legacy locations are gone" (SPEC-0117) said that `mission-control/docs` does not
  exist. It was there for the old design documents, which SPEC-0196 deleted. It now says that the folder holds nothing but
  `images/*.svg`, so a document there still fails it. Rejected: another folder for the images than in every other module.
- **D8, changed during implementation:** the README says that the AI agent stops after 8 steps, not 20. 20 is the limit of the
  API; the UI sends no number, and the default is 8.
- **D9, added at the verify stage (F-1):** the new tests read files of other modules, so these files become `inputs` of
  mission-control and oms-knowledge-base in `specs/config.json`. Without that, a repeated `spec verify` could reuse a pass from
  before such a file changed. `spec-tooling` joins the ticket's modules, because its tests cover that file.
- No new dependency and no build change.

## Risks & Mitigations

- **An oms-ui token changes and Mission Control lags behind:** the theme test fails and names the token. A ticket that changes only
  oms-ui does not run it, but CI does, and the design system page says so.
- **A class without effect after the change of colours:** the theme test looks for every class in the built CSS.
- **Illustrations state something wrong or get out of date:** the README test compares faults, scripts and variables with their
  sources. The illustrations name concepts, no counts that change with each scenario.
- **Another session works in the same checkout (SPEC-0203).** `verify:stack` builds oms-core from there; its run is agreed by
  message first.

## Test Strategy

| AC | Level | Test | What it asserts |
|---|---|---|---|
| AC-1 | unit (repository) | `tools/docs-check/test/repo.test.mjs` "the Mission Control README opens with its banner and has three illustrations" | First image is the banner; at least three more SVGs; each exists and has an alternative text |
| AC-2 | unit (repository) | same file, "the Mission Control images are complete and load nothing" | SVG rules, title or label, no external reference; opaque background, except the pair of logo files |
| AC-3 | unit (repository) | `mission-control/test/repo/docs.test.ts` "the README covers every feature", "… names only scripts that exist", "… lists every variable", "… names every fault" | Headings; `npm run` names against `package.json`; `MC_*` of `config.ts`; `fault` enum of `oms-simulator-api.yml` |
| AC-4 | unit (repository) and checks | `mission-control/test/repo/docs.test.ts` "the knowledge base page covers the suite"; okf-check, check-kb-refs, docs-check in `spec verify` | Sections on suite, faults, verification; checks pass |
| AC-5 | component and build | `mission-control/test/ui/App.test.tsx` "shows the logo on every view"; `mission-control/test/repo/theme.test.ts` "the built page has its favicon" | One image named "Mission Control" in the banner on new run, runs, live and result; file named by the built `index.html` exists |
| AC-6 | unit (repository) | `tools/docs-check/test/repo.test.mjs` "the Mission Control logo is the same drawing everywhere" | Mark and lettering of component, banner and both logo files are equal; the favicon has its simplified mark |
| AC-7 | build | `mission-control/test/repo/theme.test.ts` "each token equals oms-ui's", "only tokens colour the UI", "every class has a rule" | Values against `_tokens.scss`; no colour in sources or built CSS but the tokens; no class without effect |
| AC-8 | unit | `mission-control/test/repo/theme.test.ts` "the text and the chart lines are readable" | WCAG ratios of each text and surface pair, badges and chart colours |
| AC-9 | component | existing `mission-control/test/ui/*.test.tsx`, unchanged but for additions | Starting, stopping, listing, opening, investigating |

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | no contract |
| P-02 | Specification before code, generated models only | n/a | no API or message |
| P-03 | Never edit generated code | comply | no generated file is edited |
| P-04 | Contracts evolve compatibly | n/a | no contract change |
| P-05 | Every state change is recorded in the event log | n/a | no order state |
| P-06 | Kafka only through the transactional outbox | n/a | no message is sent |
| P-07 | Schema changes through new Liquibase changesets | n/a | no schema |
| P-08 | Concurrency and idempotency are explicit | n/a | no command or update |
| P-09 | Commands and queries stay separate | n/a | no command or query |
| P-10 | State transitions go through the state machine and task pipeline | n/a | no state transition |
| P-11 | Layering and conventions | comply | `ui/` imports only from `ui/` and `shared/`; `layers.test.ts` checks it |
| P-12 | Jackson 3 only | n/a | no Java |
| P-13 | Errors and validation follow the framework specs | n/a | errors are shown as before |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | the tests of each part are written first; every AC has one |
| P-15 | Observability | n/a | no server code |
| P-16 | Security | comply | the images load nothing from outside; a test checks it |
| P-17 | Simplicity and dependencies | comply | no dependency and no shared package; about thirty values repeated and compared (D1) |
| P-18 | Modules build standalone | comply | mission-control builds without oms-ui; only a test reads its token file |
| P-19 | Documentation follows behaviour | comply | pages below are updated in this ticket |

## Knowledge Base Updates

- `tools/mission-control.md`: new sections on the scenario suite, faults and stack verification, short, with links to the testing
  page; the look of the UI and the logo files; the two illustrations of run and suite stay in the README and are linked.
- `ui/design-system.md`: *Other apps* says that Mission Control repeats the tokens and which test compares them.
- `delivery/testing.md`: a link to the illustration of the suite.
- `log.md`: an entry.
