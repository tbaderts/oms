---
aliases: [architecture/kb-explorer]
type: Component
title: "KB Explorer"
description: "kb-explorer, from the knowledge-server repository: a React web UI for reading and searching the knowledge base, with links, typed relations and an optional chat."
tags: [component, react, knowledge-base, ui]
status: stable
updated: "2026-12-28T22:47:47Z"
component: "kb-explorer"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/kb-explorer/src/App.tsx"
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/kb-explorer/package.json"
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/kb-explorer/src/theme/tokens.css"
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/kb-explorer/src/theme/styleRules.test.ts"
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/kb-explorer/src/okf/searchSession.ts"
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/kb-explorer/src/okf/sidebar.ts"
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/kb-explorer/src/components/RelationsPanel.tsx"
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/kb-explorer/src/components/ChatPanel.tsx"
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/kb-explorer/src/App.test.tsx"
---
# KB Explorer

`kb-explorer` is the web UI of the [Knowledge Server](knowledge-server.md) and lives in the same repository,
[knowledge-server](https://github.com/tbaderts/knowledge-server). Capability:
[Knowledge Services](../capabilities/knowledge-services.md).

- **Running it.** The server's `docker compose` runs it at `http://localhost:8097`, behind nginx, which passes `/api` and
  `/mcp` on to kb-server. For development, `npm run dev` passes `/api` to a kb-server on port 8091.
- **Data.** It reads only the REST API `/api/kb` of kb-server.

## Browsing documents

- **Sidebar.** *Types* and *Folders* views, with filters for status and trust. With several repositories the Folders
  view has a section for each; one whose directory was not found is shown as unavailable.
- **Document header.** Type, status, trust tier, staleness, version, update date, description, tags, sources, and
  "Also known as" when the page has `names`.
- **Side panel.** The outline; typed relations ("Relations" and "Related from"); links and "Cited by". The relations part
  is hidden for a page without relations, which is every OMS page until relation keys are set
  ([Optional settings](knowledge-server.md#optional-settings)).
- **Links** between documents open in the app. `?doc=<path>#anchor` links to a section.

## Search

- **One bar in the header:** the query, the repository (when there are several), type and tag, and the mode *Keyword*,
  *Semantic* or *Hybrid*. Enter searches; changing the mode repeats an active search.
- **Results are kept.** After opening a result, **Back to results (n)** returns without a new search.
- **Ranks, not percentages.** Hits show `#1`, `#2`, because the scores are rank-fusion values. In hybrid mode a hit
  says whether keyword, meaning or both found it.
- **Keyboard.** `/` focuses the search; `Esc` in it clears the search and returns to the document.
- **Errors stay inline,** with the reason and a Retry for a search.

## Chat

**Chat** in the header opens a panel that answers questions from the knowledge base and can summarise the open
document. Each answer lists the documents that its tools used. kb-server runs the model. The chat is off until
`CHAT_ENABLED` is set ([Optional settings](knowledge-server.md#optional-settings)).

## Look and tests

- **Design tokens.** Colours and font sizes are written only in `src/theme/tokens.css`, a dark palette with one green
  accent. Tests reject hard-coded colours and check the contrast. The tokens are independent of those of oms-ui.
- **Tests.** `npm test` runs the plain TypeScript models with `node --test`, then the component tests with Vitest.
  `npm run build` runs them first.
