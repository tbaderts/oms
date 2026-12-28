# Proposal — SPEC-0179: Brand the project as OMSLab

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

The project has no name of its own. The README calls it "OMS", which is the name of a whole class of
software. The admin tool shows the logo and copyright line of "Acme Capital", a made-up firm, and its
favicon is a stylised A "from Acme logo". Nothing tells a visitor what the project is for: an
open-source order management system, developed with AI, for experimenting with what frontier models
can do.

The maintainer chose the name **OMSLab** on 2026-12-28, after comparing it with alternatives, and a
lab flask that fills in steps, like an order being filled, as the logo. If we do nothing, a public
repository keeps presenting itself as an unnamed system owned by a company that does not exist.

## What Changes

- The README opens with a banner that shows the OMSLab logo and name, and its first paragraph says
  that OMSLab is an open-source order management system and a platform for AI-augmented development.
- The admin tool shows the OMSLab logo in its header in place of the Acme Capital logo, and the
  footer reads "© <year> OMSLab · <app name>".
- The browser tab reads "OMSLab" and shows the flask as its favicon.
- The logo files are in the repository, in one version for dark and one for light backgrounds.
- The knowledge base's start page introduces the project by its name.

"OMS" stays the word for the kind of system, so "the OMS accepts an order" remains correct.

## Scope

### In scope

- `README.md` and the banner in `.github/readme/`.
- The admin tool: header logo, footer, page title, description and favicon.
- The logo files, and the start page of the knowledge base.

### Out of scope

- Java packages, Avro namespaces and Gradle groups: SPEC-0180.
- Names of modules, containers, topics, databases, metrics and the Keycloak realm. They describe what
  a thing is, and changing them would break configuration without telling anyone more.
- The colours of the admin tool. The logo uses the green that is already its accent.
- The ticker symbol ACME in storyboards, tests and sample data. It is an instrument, not a brand.
- Renaming the GitHub repository, and registering a domain or an account. Only the maintainer can.
- `developer-cockpit` and `knowledge-server`, which are general tools with names of their own.

## Acceptance Criteria

- **AC-1** — Given a signed-in user, when the admin tool renders, then the header holds an image with
  the accessible name "OMSLab logo", and no element's text or accessible name contains "Acme Capital".
- **AC-2** — Given the year 2031 and the app name "OMS Admin Tool", when the footer renders, then its
  text is "© 2031 OMSLab · OMS Admin Tool".
- **AC-3** — Given the built front end, when `index.html` is read, then its title is "OMSLab", its
  description names OMSLab, and the favicon it links to is a file in the build that holds the flask.
- **AC-4** — Given the light and the dark theme, when the header logo renders, then its colours come
  from the theme's tokens, and the existing style rule tests pass.
- **AC-5** — Given the repository, when `README.md` is read, then its banner's alternative text and
  first paragraph name OMSLab, the paragraph contains "open-source order management system" and
  "AI-augmented development", and every image the README links to exists.
- **AC-6** — Given the tracked files outside `specs/`, `openwiki/` and `oms-knowledge-base/log.md`,
  when they are searched for "Acme Capital" and "AcmeLogo", then there is no match.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-ui, oms-knowledge-base; also `README.md` and `.github/readme/`, which belong to no module |
| Contracts (OpenAPI / Avro) | none |
| Data (tables, migrations) | none |
| Events / Kafka topics | none |
| Consumers (oms-ui, downstream) | oms-ui: logo, footer, title and favicon; no behaviour changes |
| Knowledge base | `index.md`, `ui/admin-ui.md` if it describes the header, `log.md` |

## Open Questions

- [resolved] Which name and logo? → OMSLab, chosen by the maintainer. The flask was proposed with it
  and not objected to.
- [resolved] Does the made-up firm Acme Capital stay in the admin tool, as an example customer? →
  assumption: no. The maintainer wants the project to show its own identity, and two brands in one
  header would blur it. Easy to reverse.
- [resolved] Should the name be registered first? → assumption: no, but soon. On 2026-12-28 the GitHub
  account `omslab` and the domains omslab.org, .dev and .io looked free, and omslab.com was taken. No
  trademark search was made.
