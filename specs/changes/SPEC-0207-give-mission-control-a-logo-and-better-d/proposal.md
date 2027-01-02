# Proposal — SPEC-0207: Give Mission Control a logo and better docs

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

Mission Control has grown from a load-run tool into the place where the whole stack is tested: a scenario suite
(SPEC-0197), its run in `spec verify` (SPEC-0198), instructions to the venue (SPEC-0200) and fault injection
(SPEC-0202). Its README does not show that. It opens with one sentence on load runs, mentions the scenarios in one
paragraph under *Checks*, and is the only module with a user interface or a server that has no illustration. The
knowledge base describes the suite only on the testing page.

The UI looks like a different product than oms-ui. It uses Tailwind's default slate and sky blue, a plain text title
and no icon in the browser tab. oms-ui has design tokens, the OMSLab green as its one accent, a logo and a favicon.
OMSLab, Developer Cockpit and Knowledge Server each have a logo and a banner; Mission Control has neither.

Drafts are in [drafts/](drafts/): [banner](drafts/banner.svg), logo for [dark](drafts/logo-dark.svg) and
[light](drafts/logo-light.svg) backgrounds, and [three marks to choose from](drafts/alternatives.svg). The proposed
mark is a console screen that shows the rising steps of the OMSLab flask. The name uses the lettering of the OMSLab
logo (Outfit, SIL Open Font License), because Mission Control is a part of OMSLab and not a product of its own.

## What Changes

- The README opens with a banner, and describes each feature with its illustration.
- Three vector illustrations: the parts of Mission Control and what it talks to; the life of an order in a load run with
  the five latency figures; the scenario suite with the faults it can cause.
- The README and the knowledge base document the scenario suite, `verify:stack`, the instructions to the venue and the
  faults as features of Mission Control, and link to the testing page for the details.
- The UI shows the logo in its header and in the browser tab.
- The UI uses oms-ui's colours, font, type sizes, corners, header and tab bar. Green replaces sky blue for primary
  actions.

## Scope

### In scope

- `mission-control/README.md`, its illustrations and logo files.
- `oms-knowledge-base`: the Mission Control and design system pages, and the links to them.
- The look of all five views and the header of Mission Control's UI.
- The line on Mission Control in the root README.

### Out of scope

- New functions in the UI, for example starting the scenario suite from it or showing its report.
- Changes to what the views show, to the server, its API or the scenarios.
- A light theme. oms-ui has none either.
- A package of components or styles shared by both UIs. Each stays its own build.
- Changes to oms-ui and to the OMSLab logo.
- Screenshots in the README. They go out of date with every change of the UI.

## Acceptance Criteria

- **AC-1** — Given the repository, when `mission-control/README.md` is read, then its first image is the Mission Control
  banner with an alternative text, and it embeds at least three further vector illustrations that exist in the
  repository, each with an alternative text.
- **AC-2** — Given every logo, banner and illustration file of Mission Control, when its SVG is read, then it is
  well-formed, has a title or label, loads nothing from outside the file, and is legible on GitHub's light and dark
  pages: it has an opaque background, or there is one logo file for each.
- **AC-3** — Given the README, when it is read, then it has a section for each of load runs, scenario suite, fault
  injection, stack verification and AI investigation; and every npm script it names exists in `package.json`, every
  `MC_*` variable that the server's configuration reads is listed, and every fault that the simulator's contract offers
  is named.
- **AC-4** — Given the knowledge base, when the Mission Control page is read, then it describes the scenario suite, the
  faults and the stack verification, and the repository's documentation checks (okf-check, check-kb-refs, docs-check)
  pass.
- **AC-5** — Given the UI on any view, when it renders, then its header shows one image with the accessible name
  "Mission Control", and the page names a favicon that the built UI contains.
- **AC-6** — Given the logo in the UI and the logo and banner files, when their drawings are compared, then mark and
  lettering are the same; the favicon may draw a simplified mark.
- **AC-7** — Given the colour, font, type size and corner values of Mission Control's UI, when they are compared with
  oms-ui's tokens, then every value with the same name is equal; and no view or component uses a colour that is not one
  of these tokens, charts included.
- **AC-8** — Given the UI's tokens, when contrast is computed, then body text and text on the accent button reach 4.5:1
  on every surface they are used on, and muted text and chart lines reach 3:1.
- **AC-9** — Given the existing component tests of the UI, when they run after the change, then they pass with no
  expectation on behaviour removed: starting, stopping, listing, opening and investigating a run work as before.

## Impact

| Area | Impact |
|---|---|
| Modules | mission-control, oms-knowledge-base (a mission-control change also runs the module stack in `spec verify`) |
| Contracts (OpenAPI / Avro) | none |
| Data (tables, migrations) | none |
| Events / Kafka topics | none |
| Consumers (oms-ui, downstream) | none; a later change of an oms-ui token must be repeated in Mission Control, and a test says so |
| Knowledge base | `tools/mission-control.md`, `ui/design-system.md` (Mission Control now follows its tokens), `delivery/testing.md` (link), `log.md` |

## Open Questions

- [resolved] A logo of its own, or the OMSLab logo? → assumption: its own mark in the OMSLab lettering and colours, so
  that it is recognisable and still part of OMSLab. The choice of mark is the requester's, with this approval: 1 is
  proposed, 2 and 3 are in `drafts/alternatives.svg`.
- [resolved] How close should the UI come to oms-ui? → assumption: the same tokens, header and tab bar; the layout of
  the views stays.
- [resolved] Are the sky blue and violet of the charts kept? → assumption: no; the charts take their colours from
  oms-ui's tones, with green for completed orders.
