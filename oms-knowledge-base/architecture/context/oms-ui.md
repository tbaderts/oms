---
aliases: [architecture/oms-ui]
type: Component
title: "OMS UI"
description: "React admin tool and trade blotter."
tags: [component, react, ui]
status: draft
updated: "2026-12-15T12:00:00Z"
component: "oms-ui"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-ui/frontend/src/App.tsx"
  - resource: "repo:oms-ui/frontend/package.json"
---
# OMS UI

React, TypeScript, AG Grid, Tailwind. Capability: [Admin UI](../../capabilities/admin-ui.md). Specifications:
[Admin UI](../../ui/admin-ui.md), [Design System](../../ui/design-system.md).

Context: [System Context](system-context.md).

Its Spring Boot backend serves the frontend and the [Market Data API](../../domain/interfaces/market-data-api.md)
for [Order Entry](../../ui/order-entry.md). It forwards those requests to the
[Price Service](price-service.md), which holds the market data key (SPEC-0079). oms-ui itself has
no provider and no key.

## Build and test

The frontend (`oms-ui/frontend`) builds with **Vite** and tests with **Vitest** (SPEC-0110; it was
Create React App before).

- `npm run build` type-checks (`tsc --noEmit`) and writes the production build to
  `frontend/build/`. Gradle's `buildReact` and `copyReactBuild` put it into the jar's static
  resources, which `StaticFrontendTest` checks.
- `npm start` serves on port 3000 and proxies `/api` to oms-core on `http://localhost:8090`. The
  compose Grafana also uses port 3000, so the dev server cannot start while Grafana runs.
- The rsocket libraries need a global `Buffer`. `vite.config.mts` aliases `buffer` to the npm
  package, and `src/polyfills.ts`, imported first by `src/index.tsx`, sets `globalThis.Buffer`.
- `npm test` runs the unit tests once; `npm run e2e` runs the Playwright browser test against the
  compose stack ([Testing](../../delivery/testing.md)). `npm run lint` (ESLint hook rules) runs on
  demand and as one of oms-ui's `spec verify` commands (SPEC-0126), where an error fails the
  ticket's verify and warnings do not. It is not part of the gradle build or CI.
