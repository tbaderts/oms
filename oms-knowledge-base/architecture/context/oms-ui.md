---
aliases: [architecture/oms-ui]
type: Component
title: "OMS UI"
description: "The web application of the OMS: a React frontend for order entry, blotters and administration, served by a small Spring Boot backend that forwards market data; how it is built and tested."
tags: [component, react, ui, frontend, vite]
status: stable
updated: "2026-12-28T23:42:07Z"
component: "oms-ui"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-ui/frontend/src/App.tsx"
  - resource: "repo:oms-ui/frontend/package.json"
  - resource: "repo:oms-ui/src/main/resources/application.yml"
  - resource: "repo:oms-ui/src/test/java/org/omslab/ui/StaticFrontendTest.java"
relations:
  dependsOn:
    - /architecture/context/oms-contracts.md
    - /architecture/context/oms-core.md
    - /architecture/context/streaming-service.md
    - /architecture/context/price-service.md
  decidedBy: [ADR-007]
---
# OMS UI

oms-ui (port 8080) is the web application of the OMS. Its place among the services is in the
[C4 Model](c4-model.md); what users can do with it is in
[Admin UI (capability)](../../capabilities/admin-ui.md).

## Frontend and backend of oms-ui

- **Frontend** (`oms-ui/frontend`): React, TypeScript, AG Grid and Tailwind. The browser calls
  oms-core for commands and queries and the [Streaming Service](streaming-service.md) for live rows.
  Pages: [Admin UI](../../ui/admin-ui.md), [Order Entry](../../ui/order-entry.md),
  [Design System](../../ui/design-system.md).
- **Backend:** a small Spring Boot application. It serves the frontend, tells it the addresses of the
  other services (`ConfigController`), and forwards the
  [Market Data API](../../domain/interfaces/market-data-api.md) to the
  [Price Service](price-service.md) (`PriceServiceClient`). It holds no provider key.

## Building and testing the frontend

The frontend builds with **Vite** and tests with **Vitest**.

- `npm run build` type-checks (`tsc --noEmit`) and writes the production build to `frontend/build/`.
  Gradle's `buildReact` and `copyReactBuild` put it into the jar's static resources, which
  `StaticFrontendTest` checks.
- `npm start` serves on port 3000 and proxies `/api` to oms-core on `http://localhost:8090`. The
  compose Grafana uses port 3000 too, so stop Grafana first. The backend's own paths (`/api/config`,
  `/api/market-data`) go to oms-core as well, which does not have them: the frontend then uses its default
  settings, and order entry has no instrument search or quotes.
- `npm test` runs the unit tests once. `npm run e2e` runs the Playwright browser test against the
  compose stack ([Testing](../../delivery/testing.md)).
- `npm run lint` runs on demand and in oms-ui's `spec verify`, where an error fails the ticket. It is
  not part of the Gradle build or CI.
- The rsocket libraries need a global `Buffer`. `vite.config.mts` aliases `buffer` to the npm package,
  and `src/polyfills.ts`, imported first by `src/index.tsx`, sets `globalThis.Buffer`.
