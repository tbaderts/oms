# Proposal — SPEC-0181: Use the outlined OMSLab logo everywhere

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

SPEC-0179 gave the project its flask logo, with the name written as SVG text in whatever sans-serif
font the reader's computer has. The name therefore looks different on each machine. The maintainer has
since asked for a logo to use on GitHub, and a set was drawn on 2026-12-28: the same flask, with "OMS"
in bold and "Lab" in a lighter, green weight, and the letters as outlines.

The project now has two versions of its logo. SPEC-0179 (decision D2) kept text because outlines need a
font with a suitable licence, and a tool. Both are now at hand: the letters come from Outfit, which is
under the SIL Open Font License, and the drawings exist. If we do nothing, the GitHub avatar and link
preview will not match the README and the admin tool. The two sets also use different dark backgrounds,
and the favicon's three steps blur at 16 pixels.

## What Changes

- The README banner, the README logo files and the admin tool's header show the new lettering: "OMS"
  bold, "Lab" lighter and green. It looks the same on every computer.
- The favicon shows a simplified flask, with a heavier outline and two steps instead of three.
- The repository gains the sources of the GitHub avatar and of the link preview image.
- Every logo file with a dark background uses the admin tool's background colour, `#0e1318`.

## Scope

### In scope

- `.github/readme/`: the banner and the two logo files, and the new avatar and link preview sources.
- The admin tool's header logo and favicon.
- The checks that compare the logo files, and the knowledge base pages that describe the logo.

### Out of scope

- The name, the flask itself, the green, and all other colours of the admin tool.
- The other text in the banner, which stays text.
- Loading a web font, or using Outfit for anything but the logo.
- Uploading the avatar and the link preview to GitHub. Only the maintainer can, in the web settings.
- `openwiki/`, which is generated.

## Acceptance Criteria

- **AC-1** — Given the banner, the two logo files, the link preview source and the admin tool's header
  logo, when their SVG is read, then the name OMSLab is drawn with paths, those paths are the same
  letter shapes in all five apart from position and scale, and no text element holds the name.
- **AC-2** — Given a signed-in user, when the admin tool renders, then the header holds one image with
  the accessible name "OMSLab logo", "OMS" takes the surrounding text colour, "Lab" and the flask's
  contents take the accent token, and the existing style rule tests pass.
- **AC-3** — Given the header at its present height, when the new logo renders, then the height of the
  header is unchanged and the logo is not cut off or distorted.
- **AC-4** — Given the favicon served by the built front end, when it is read, then it holds the
  simplified flask with two steps; and every other logo file holds the same three-step flask.
- **AC-5** — Given the logo files that have a background (banner, avatar, link preview, favicon), when
  they are read, then each background is `#0e1318`.
- **AC-6** — Given the logo SVG files, when they are checked, then each has an accessible name or title
  that contains "OMSLab" and loads nothing from outside, neither a font, an image nor a script.
- **AC-7** — Given the avatar and link preview sources, when their size is read, then the avatar is
  square and the link preview is 1280 × 640.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-ui, oms-knowledge-base; also `.github/readme/` and `tools/docs-check/test/`, which belong to no module |
| Contracts (OpenAPI / Avro) | none |
| Data (tables, migrations) | none |
| Events / Kafka topics | none |
| Consumers (oms-ui, downstream) | oms-ui: header logo and favicon; no behaviour changes |
| Knowledge base | `ui/admin-ui.md`, `ui/design-system.md`, `log.md` |

## Open Questions

- [resolved] When does it run? → After SPEC-0180 is committed. That ticket has changes in most of the
  repository, and the front end is shared.
- [resolved] Which dark background, the green-black of the new files or the slate of SPEC-0179? →
  assumption: the slate `#0e1318`, because the admin tool already uses it. The avatar and link preview
  images drawn on 2026-12-28 are green-black, so they are exported again in this ticket.
- [resolved] Are the exported PNG images committed? → assumption: no. The repository keeps media out of
  commits, so it holds the SVG sources; the PNGs for the upload are handed to the maintainer.
- [resolved] May the letters be used? → assumption: yes. The SIL Open Font License covers the font
  software and does not restrict artwork made with it. No font file is added.
- [deferred] Where do the drawings come from at the design stage? → safe to defer: they are SVG files on
  the maintainer's machine, in the folder `omslab-brand` next to this checkout.
