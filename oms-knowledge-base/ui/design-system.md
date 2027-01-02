---
type: Specification
title: "Design System"
description: "The visual language of the OMS UI: design tokens in theme/_tokens.scss (surfaces, text, brand accent, status tones, borders, spacing, shape, type), their TypeScript mirror for AG Grid, and the tests that enforce token use and contrast."
tags: [ui, design-system, tokens, accessibility, ag-grid]
status: stable
updated: "2027-01-02T11:31:28Z"
sources:
  - resource: "repo:oms-ui/frontend/src/theme/_tokens.scss"
  - resource: "repo:oms-ui/frontend/src/theme/tokens.ts"
  - resource: "repo:oms-ui/frontend/src/theme/agGridTheme.ts"
  - resource: "repo:oms-ui/frontend/src/theme/styleRules.test.ts"
  - resource: "repo:oms-ui/frontend/src/theme/contrast.test.ts"
  - resource: "repo:oms-ui/frontend/src/theme/gridModules.ts"
  - resource: "repo:oms-ui/frontend/src/theme/gridModules.test.tsx"
  - resource: "repo:oms-ui/frontend/src/components/OmsLabLogo.tsx"
relations:
  specifies: [/capabilities/admin-ui.md]
---
# Design System

The OMS UI is a dark, dense trading interface: slate neutrals, the OMSLab green as the one
brand accent, and colour reserved for meaning (status, side, warnings). Screens and behaviour are
specified in [Admin UI](admin-ui.md).

## Colour and other design tokens

`oms-ui/frontend/src/theme/_tokens.scss` is **the only place colours and font sizes are written as
values**. Everything else uses its CSS custom properties (`--oms-*`).

| Group | Tokens | Use |
|---|---|---|
| Surfaces | `--oms-bg`, `--oms-surface`, `--oms-surface-raised`, `--oms-surface-overlay`, `--oms-odd-row`, `--oms-scrim` | From the page up: background, panels, raised panels, overlays, grid striping, modal scrim |
| Text | `--oms-text`, `--oms-text-muted`, `--oms-text-strong`, `--oms-text-on-accent` | Body, secondary, emphasis, text on the accent |
| Brand accent | `--oms-accent`, `-hover`, `-active`, `-bg`, `-bg-strong` | Primary actions, selection, focus |
| Tones | `--oms-success`, `--oms-warning`, `--oms-danger`, `--oms-info`, `--oms-neutral`, `--oms-violet`, `--oms-orange`, `--oms-teal`, each with a `-bg` tint | Status badges and indicators; blue is information only |
| Borders and interaction | `--oms-border`, `-light`, `-strong`, `-hover`, `--oms-input-bg`, `--oms-input-border`, `--oms-hover`, `--oms-selection`, `--oms-focus-ring` | Separators, inputs, hover, selected rows, keyboard focus |
| Code | `--oms-syntax-*` | The JSON viewer |
| Elevation | `--oms-shadow-md`, `--oms-shadow-lg` | Menus, dialogs |
| Spacing | `--oms-space-1` … `--oms-space-6` (0.25 to 2 rem) | Padding and gaps |
| Shape and type | `--oms-radius-sm/md/lg` (3, 6, 10 px), `--oms-font-family`, `--oms-font-mono`, `--oms-font-size-2xs` … `-xl` (0.6875 to 1.25 rem) | Corners, the type scale |

## AG Grid

The grids use AG Grid's Theming API: `agGridTheme.ts` builds `omsGridTheme` (Quartz, dark) from
`tokens.ts`, a TypeScript mirror of the tokens AG Grid needs. This covers colours and the type
scale: cells use `--oms-font-size-sm` and headers use `--oms-font-size-xs`. A token change
therefore reaches the grid without editing the theme.

The OMSLab logo (`OmsLabLogo.tsx`), a lab flask that fills in steps, also takes its colours from tokens:
- the glass and "OMS" use `currentColor`;
- the contents and "Lab" use `--oms-accent`, the brand green.

The name is drawn as outlines, not as text, so it looks the same on every computer (SPEC-0181). The
letters come from the font Outfit (SIL Open Font License); the font itself is not in the repository.

These files repeat the drawing with fixed colours. Dark backgrounds are `#0e1318`, the UI's own:

| File | Use |
|---|---|
| `.github/readme/omslab-banner.svg` | The banner of the README |
| `.github/readme/omslab-logo-dark.svg`, `omslab-logo-light.svg` | The logo for dark and for light backgrounds |
| `.github/readme/omslab-avatar.svg` | Source of the GitHub avatar, 1024 × 1024: the flask alone |
| `.github/readme/omslab-link-preview.svg` | Source of the preview image GitHub shows for links, 1280 × 640 |
| `oms-ui/frontend/public/favicon.svg` | The browser tab. A simplified flask, with a heavier glass and two steps, stays readable at 16 pixels |

GitHub takes the avatar and the link preview as PNG, uploaded by hand in its web settings, so export and
upload them again after a change. A test in `tools/docs-check` compares the flask and the letters of all
files, so change them together.

### Modules

The grids register only the AG Grid Community modules they use, listed in `theme/gridModules.ts`
and registered by `theme/agGridModules.ts`.
- **Size.** The list replaces `AllCommunityModule` and keeps the main bundle smaller.
- **Development builds** also register `ValidationModule`. A feature whose module is missing then
  shows in the console as AG Grid error #200, instead of failing silently.
- **Column filters** exist only in the grid of the order detail's Executions tab (the Fills grid): text, number and date filters.
  The date filter is for Transact Time, whose ISO strings AG Grid filters as dates. The blotters
  have none; the backend applies their filter ([Admin UI](admin-ui.md#3-filter-builder-filterbuildertsx)).

`theme/gridModules.test.tsx` checks the list:
- it runs real grids with both blotters' and the Fills grid's column definitions and options, on
  exactly that list;
- it exercises sort, transactions, cell flashing and column sizing in the blotters, and filters,
  sort and row clicks in the Fills grid;
- it fails on error #200, or when a filter or sort does nothing;
- it fails when a blotter header shows a filter button or a blotter grid holds a client-side filter
  (SPEC-0132);
- it also leaves out each module in turn and expects the failure, so every listed module is needed.

When you use a new grid feature in a blotter, add it to that test. The test then names the module
to add.

## Icons and badges

Icons are inline SVGs in `components/icons/Icon.tsx`, stroked in the current text colour. They are
`aria-hidden`, so each one stands next to its text or on a button with an `aria-label`.

Enum values are badges with the metamodel's label. The colour comes from the meaning of the value:

| Field | Tones |
|---|---|
| Side | buy is success, sell is danger |
| State | new, `UNACK` and live are info, filled is success, `CXL`, `PCXL` and `PMOD` are warning, `REJ` is danger, closed and expired are neutral |
| Execution status | applied is success, busted is danger, corrected is warning |
| Order type | market is violet, limit is info, stop is orange |
| Time in force | teal |

## Contrast and token rules the tests enforce

`theme/styleRules.test.ts`:
- only colour tokens and font-size tokens are used outside the token file;
- the same holds in the TS/TSX sources (SPEC-0060), with `tokens.ts` as the only exception:
  - no hex colour or colour function (`rgb()`, `hsl()`, …) in any string, whether inline `style`,
    an SVG attribute or anything set from JS;
  - no literal colour, named colours included, in a colour-valued style property (`color`,
    `background`, `border…`, `fill`, `boxShadow`, …) or an SVG colour attribute (`fill`, `stroke`,
    `stopColor`, …). This covers values in quotes, in `{…}` expressions and in conditionals;
    `none`, `currentColor`, `transparent`, `inherit`, `url(#…)` and `var(--oms-…)` are allowed;
  - no literal `fontSize:`;
- `tokens.ts` mirrors `_tokens.scss` exactly;
- badges are not uppercased or letter-spaced;
- every stylesheet is imported, and no rule targets a class nothing renders.

`theme/contrast.test.ts` (WCAG):
- body text meets 4.5:1 on every surface, and the text on the accent button meets 4.5:1;
- muted and badge text meet 3:1;
- no leftover VS Code palette value remains.

## Other apps

[Mission Control](../tools/mission-control.md#9-look-of-the-ui) has the same look. It builds without oms-ui, so it repeats the
tokens it needs, under the same names, in `mission-control/src/ui/index.css`. Its test `test/repo/theme.test.ts` fails when a
value differs: **when you change a token here, change it there too.** A ticket for oms-ui alone does not run that test; CI does.

The [KB Explorer](../tools/kb-explorer.md) has tokens of its
own (`--kb-*`), which are not synchronised with oms-ui.

## Adding a token

Add the value to `_tokens.scss` (and to `tokens.ts` if AG Grid needs it), use the custom property,
and let the two tests prove the rest. A new colour needs a reason: prefer an existing tone.
