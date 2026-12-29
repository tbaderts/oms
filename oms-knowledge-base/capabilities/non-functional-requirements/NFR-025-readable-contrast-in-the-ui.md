---
type: Requirement
title: "Readable contrast in the UI"
description: "Text in the admin UI has enough contrast with its background to be read."
tags: [non-functional, accessibility, ui, theme]
status: stable
updated: "2026-12-28T22:47:40Z"
id: "NFR-025"
priority: "should"
implementation: "implemented"
capability: "/capabilities/admin-ui.md"
category: "accessibility"
metric: "Contrast ratio between text and background (WCAG formula)"
target: "4.5:1 for body text and the accent button; 3:1 for muted and badge text"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T22:47:40Z" }
sources:
  - resource: "repo:oms-ui/frontend/src/theme/tokens.ts"
  - resource: "repo:oms-ui/frontend/src/theme/_tokens.scss"
  - resource: "repo:oms-ui/frontend/src/theme/contrast.test.ts"
  - resource: "repo:oms-ui/frontend/src/theme/styleRules.test.ts"
---
# NFR-025 Readable contrast in the UI

Text in the admin UI has enough contrast with its background to be read.

| Category | Metric | Target |
|---|---|---|
| accessibility | Contrast ratio between text and background (WCAG formula) | 4.5:1 for body text and the accent button; 3:1 for muted and badge text |

## How it is met

All colours are tokens in `_tokens.scss`. `tokens.ts` mirrors them for the grid.

## How it is verified

`contrast.test.ts` computes the ratio for body text, muted text, the accent button and the badge colours on their
backgrounds, and fails below the target. `styleRules.test.ts` keeps both token files equal.

## Known gaps

- 3:1 for muted and badge text is below the 4.5:1 that WCAG level AA asks of text in normal size.
- Only contrast is checked. No requirement covers keyboard use or screen readers.

Capability: [Admin UI](../admin-ui.md).
