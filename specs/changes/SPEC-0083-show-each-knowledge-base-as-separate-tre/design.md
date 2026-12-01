# Design — SPEC-0083: Show each knowledge base as separate tree

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

The developer cockpit is a separate repository (`../developer-cockpit`, Electron + React +
TypeScript, tests with vitest). Paths below are relative to it.

- `src/main/services/KbService.ts` scans the main knowledge base (`kbPath`) with an empty prefix
  and each additional root (`KbRoot {name, path}`) under the prefix `<name>/`. `getCategories()`
  builds one folder forest from every document's `folder`. The main bundle's top-level folders and
  each additional root (`openwiki`) therefore end up as siblings, with `root` (main-bundle
  root-level files) last. A missing additional root is skipped silently: `scanDirectory` returns
  when `!fs.existsSync`. `getDocuments(folder)` lists a folder's own documents by category id
  (`openwiki/oms-core`, `domain/model`, `root`). An additional root's own root-level files have
  folder `openwiki`.
- `src/main/ipc/kb.ipc.ts` exposes `kb:getCategories`, `kb:getDocuments`, `kb:getTypeGroups`, …
  `src/main/preload.ts` binds them as `window.cockpit.kb.*`, and `src/shared/types/ipc.ts` types
  them.
- `src/renderer/stores/knowledgeBase.ts` (zustand) loads `categories`. `KnowledgeBaseView.tsx`
  passes them to `KbTree.tsx`, which toggles between Folders (`CategoryTree.tsx`, lazy
  `getDocuments` per expanded folder) and Types (`TypeSection`, collapsible with `aria-expanded`).
- `ConfigService.getKnowledgeBasePath()` / `getAdditionalKnowledgeRoots()` provide the roots.
  `kbRootName()` in `src/shared/kbPath.ts` names a root by its last folder.
- **Closest example:** kb-explorer's `RepositoryView` / `RepositorySection` in
  `knowledge-server/kb-explorer/src/components/TreeView.tsx`, with `repositoryForest()` in
  `src/okf/sidebar.ts`. With one repository it shows the plain tree. With several, it shows one
  collapsible section per repository (Database icon, name), and an unavailable repository is a
  disabled row labelled "unavailable". Inside the cockpit, the collapsible `TypeSection` in
  `KbTree.tsx` is the pattern for the section header.
- Read: proposal.md, `oms-knowledge-base/capabilities/use-cases/UC-016-browse-knowledge.md`, the
  cockpit README section on `knowledgeBase.additionalRoots`, `test/main/KbService.test.ts`,
  `test/renderer/KbTree.test.tsx`, `test/main/kb.ipc.test.ts`.

## Approach

Add a grouped view of the existing folder forest. Category ids, document paths and
`getDocuments` don't change.

1. **Shared type** (`src/shared/types/kb.ts`):
   ```ts
   /** One knowledge base in the Folders tree: the main root or an additional root (SPEC-0083). */
   export interface KbBase {
     /** Shown as the section header: the root's last folder name (`oms-knowledge-base`, `openwiki`). */
     name: string;
     /** False when the configured folder does not exist; such a base has no categories. */
     available: boolean;
     /** Documents in this base, navigation files (index.md, log.md) not counted. */
     documentCount: number;
     /** Its folder tree, with the base's own folder removed; ids unchanged, so getDocuments works. */
     categories: KbCategory[];
   }
   ```
2. **`KbService`**:
   - The constructor gets an optional third parameter, `mainName = path.basename(kbPath)`.
     `kb.ipc.ts` passes `kbRootName(configService.getProject().config.knowledgeBase.rootPath)`
     when it is non-empty. Fallback: `path.basename(configService.getKnowledgeBasePath())`.
   - `scan()` records availability: `fs.existsSync(path)` for the main root and for each
     additional root.
   - New `getBases(): KbBase[]`, built from `getCategories()`:
     - **Main base:** name `mainName`, and every top-level category whose id is not an additional
       root's name, in the current order (`root` last). `documentCount` is the sum of their counts.
     - **Each additional root, in constructor (project-file) order:** take the category whose id is
       `root.name`. Its `categories` are that category's `subcategories`. If the root has its own
       non-navigation documents (folder === `root.name`), append a synthetic category
       `{ id: root.name, name: 'root', path: root.path, documentCount: <own docs>, subcategories: [] }`,
       so they show in a `root` folder, as the main bundle's do. `getDocuments(root.name)` already
       returns them. `documentCount` is the original category's count.
     - **An unavailable root:** `{ name, available: false, documentCount: 0, categories: [] }`, at
       its position in the list.
   - `getCategories()` is unchanged, so its existing tests, and anyone else using
     `kb:getCategories`, keep working.
3. **IPC:** `kb:getBases` handler in `kb.ipc.ts`, `getBases: () => ipcRenderer.invoke('kb:getBases')`
   in `preload.ts`, and `getBases(): Promise<KbBase[]>` in `src/shared/types/ipc.ts`.
4. **Store:** `knowledgeBase.ts` gains `bases: KbBase[]`. `loadCategories()` also fetches
   `getBases()`, in the same `try` (one more await), so a rescan refreshes both.
5. **Renderer:**
   - `KnowledgeBaseView` passes `bases` to `KbTree` (`<KbTree categories={categories} bases={bases} …>`).
   - In `KbTree`'s Folders view:
     - If `bases.length <= 1` (no additional roots), render `<CategoryTree categories={categories} …>`
       exactly as today (AC-5).
     - Otherwise render `bases.map(b => b.available ? <BaseSection …><CategoryTree categories={b.categories} …/></BaseSection> : <UnavailableBase name={b.name}/>)`.
   - `BaseSection` follows `TypeSection`: a button with `aria-expanded`, chevron, a `Database` icon
     (lucide-react, already a dependency), the name and `documentCount`. It is expanded by default,
     holds local `useState`, and its children are indented `ml-2`.
   - `UnavailableBase` is a non-button `div` with `aria-disabled="true"`, a Database icon, the name,
     an "unavailable" badge, and the `title` "The knowledge base folder was not found", as in
     kb-explorer.
   - Both components live in `KbTree.tsx` next to `TypeSection`.
6. **Docs:** update the cockpit README's `additionalRoots` bullet, the `cockpit.yaml` comment in oms
   ("shown as openwiki/ next to the knowledge base"), and UC-016.

```mermaid
sequenceDiagram
  participant V as KnowledgeBaseView
  participant S as knowledgeBase store
  participant P as preload (kb.getBases)
  participant I as kb.ipc
  participant K as KbService
  V->>S: loadCategories()
  S->>P: getCategories(), getBases()
  P->>I: kb:getBases
  I->>K: getBases()
  K-->>V: KbBase[] (main first, then additional roots)
  V->>V: KbTree: one BaseSection per base (or plain CategoryTree if one base)
```

Where each What-Changes bullet happens:

| What Changes bullet | Where |
|---|---|
| One section per knowledge base, main first, expanded | `KbService.getBases` order; `KbTree` → `BaseSection` (default open) |
| Section holds own folders, base folder removed; main `root` stays | `getBases` (additional root: its subcategories + synthetic `root`) |
| Missing root listed, disabled, "unavailable" | `scan()` availability; `UnavailableBase` |
| No additional roots → today's tree | `KbTree` falls back to `CategoryTree(categories)` |
| Paths unchanged | category ids and `getDocuments`/`getDocument` untouched |

## Contract Changes

None. No OpenAPI or Avro is involved. The only interface added is the cockpit's internal Electron
IPC channel `kb:getBases`. It is additive, and existing channels are unchanged.

## Data & Persistence

None. The cockpit reads Markdown files from disk and has no database.

## Events & Messaging

None. Nothing touches `order_events`, the outbox or Kafka.

## Domain, State & Orchestration

None. No order state, state machine, task pipeline or validation is involved. This is a desktop UI
change.

## Alternatives & Decisions

- **Decision: add `getBases()` and keep `getCategories()` unchanged.** Alternative: change
  `getCategories()` to return per-base trees, or prefix main-bundle category ids. Rejected because
  category ids are also the `getDocuments` keys, and existing tests and callers rely on the current
  shape. A separate grouped view is additive and keeps every path stable, which the proposal
  requires.
- **Decision: group in the main process, not the renderer.** Alternative: the renderer splits the
  categories by matching ids against the configured additional-root names. Rejected because the
  renderer would need the root names and availability, which only `KbService` knows after the
  scan.
- **Decision: an additional root's own root-level files go in a `root` folder.** Alternative: list
  them as loose documents directly under the section header, as kb-explorer does. Rejected because
  `CategoryTree` renders only folders at the top level, and a synthetic `root` category reuses it
  unchanged. It also matches how the main bundle already shows its root-level files.
- **Decision: the main base is named after the configured root's last folder** (`kbRootName`),
  which is the name kb-server serves it under.
- **Changed during implementation: no `mainName` constructor parameter.** The main base is
  named `path.basename(kbPath)`. `kbPath` is the resolved configured root, so its last folder is
  what `kbRootName` would give. The IPC handler doesn't need `getProject()`, which the existing
  `kb.ipc` test fakes don't provide.
- **Changed during implementation: the store loads `bases` after `categories`, separately**
  (`getBases().catch(() => [])`) rather than in a `Promise.all`. A failed or missing `getBases`
  then leaves today's plain folder tree working instead of losing the categories too.
- **Dependencies:** none added. `lucide-react`'s `Database` icon is already installed.

## Risks & Mitigations

- **A main-bundle folder with the same name as an additional root** (e.g. a folder `openwiki/` in
  `oms-knowledge-base`) is already ambiguous today. `getBases` assigns that category id to the
  additional root. This is out of scope; the README already states that additional roots are served
  under their name.
- **Section state lost on rescan:** `BaseSection` holds local state keyed by name, so a rescan
  re-renders it with the same key and keeps it open or closed. Not persisted across restarts, which
  the proposal accepted.
- **An extra IPC round trip on load:** negligible (in-memory data), done in the same
  `loadCategories`.

## Test Strategy

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | unit (main) | `test/main/KbService.test.ts` › "groups the folder tree by knowledge base, main root first (SPEC-0083)" | `getBases()` returns `[oms-knowledge-base, openwiki]`, both available. Main categories have no `openwiki` and include `root`. openwiki's categories are its own subfolders plus `root` for its root-level docs. |
| AC-1 | unit (renderer) | `test/renderer/KbTree.test.tsx` › "shows one expanded section per knowledge base (SPEC-0083)" | Two section buttons in order `oms-knowledge-base`, `openwiki`, both `aria-expanded="true"`. Each shows its own folders, and there is no `openwiki` folder under the main section. |
| AC-2 | unit (renderer) | `test/renderer/KbTree.test.tsx` › "opens a document of an additional knowledge base (SPEC-0083)" | Expanding `oms-core` in the openwiki section calls `getDocuments('openwiki/oms-core')`. Clicking the document calls `onSelect` with its unchanged path. |
| AC-2 | unit (main) | `test/main/KbService.test.ts` › "groups the folder tree by knowledge base, main root first (SPEC-0083)" | `getDocuments(<openwiki subcategory id>)` and `getDocument('openwiki/…')` return the file from the openwiki folder. |
| AC-3 | unit (renderer) | `test/renderer/KbTree.test.tsx` › "collapses and expands a knowledge base section on its own (SPEC-0083)" | Clicking the openwiki header sets `aria-expanded="false"` and hides its folders, while the main section stays expanded. A second click restores it. |
| AC-4 | unit (main) | `test/main/KbService.test.ts` › "lists a missing additional root as unavailable (SPEC-0083)" | `getBases()[1]` is `{ name: 'openwiki', available: false, documentCount: 0, categories: [] }`. |
| AC-4 | unit (renderer) | `test/renderer/KbTree.test.tsx` › "shows an unavailable knowledge base disabled (SPEC-0083)" | The openwiki row has `aria-disabled="true"`, the text "unavailable", is not a button, and has no folders. |
| AC-5 | unit (renderer) | `test/renderer/KbTree.test.tsx` › "keeps the plain folder tree with a single knowledge base (SPEC-0083)" | With one base, the main name is not rendered and the top-level folders show as before (the existing "shows folders by default" test also keeps passing). |
| AC-5 | unit (main) | `test/main/KbService.test.ts` › "a single knowledge base is one base with today's categories (SPEC-0083)" | `getBases()` has length 1 and `categories` deep-equals `getCategories()`. |
| AC-6 | unit (main) | `test/main/KbService.test.ts` › "groups the folder tree by knowledge base, main root first (SPEC-0083)" | Each base's `documentCount` equals its non-navigation document count, and their sum equals the number of scanned non-navigation documents. |
| AC-6 | unit (renderer) | `test/renderer/KbTree.test.tsx` › "shows one expanded section per knowledge base (SPEC-0083)" | Each section header shows its `documentCount`. |
| all | unit (main) | `test/main/kb.ipc.test.ts` › "kb:getBases returns the grouped tree (SPEC-0083)" | The IPC handler is registered and returns `KbService.getBases()`, with the main base named from the configured root. |

The cockpit's module verify (`npm run typecheck`, `npm test` in `../developer-cockpit`) runs all of
these.

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No OpenAPI/Avro contracts involved. Change is in the cockpit's internal IPC. |
| P-02 | Specification before code, generated models only | n/a | No contract-generated models are involved. The new `KbBase` type is the cockpit's own shared IPC type, defined in `src/shared/types/kb.ts` like its siblings. |
| P-03 | Never edit generated code | comply | No generated files are touched. |
| P-04 | Contracts evolve compatibly | comply | Additive IPC channel `kb:getBases`. Existing `kb:getCategories`/`getDocuments` keep their shapes and ids. |
| P-05 | Every state change is recorded in the event log | n/a | No order state changes. Read-only file browsing in a desktop tool. |
| P-06 | Kafka only through the transactional outbox | n/a | No Kafka. |
| P-07 | Schema changes through new Liquibase changesets | n/a | No database. |
| P-08 | Concurrency and idempotency are explicit | n/a | No persistence or message consumption. `getBases` is a pure read of the in-memory scan. |
| P-09 | Commands and queries stay separate | n/a | No OMS command/query APIs involved. |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No order state. |
| P-11 | Layering and conventions | comply | Follows the cockpit's existing layering: service (`KbService`) → IPC handler → preload → zustand store → view. The section UI mirrors `TypeSection` and kb-explorer's `RepositorySection`. |
| P-12 | Jackson 3 only | n/a | TypeScript module, no Java. |
| P-13 | Errors and validation follow the framework specs | comply | No API errors. Store failures keep the existing pattern (caught and left empty, as `loadCategories` does). A missing folder is shown as "unavailable", not swallowed. |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Every AC is mapped to vitest tests in `KbService.test.ts`, `KbTree.test.tsx` and `kb.ipc.test.ts`, written before the implementation. |
| P-15 | Observability | n/a | Desktop UI read path, no new flow to instrument. No `console` logging added. |
| P-16 | Security | comply | No secrets. The IPC handler takes no input, and only configured roots are read. |
| P-17 | Simplicity and dependencies | comply | One service method, one IPC channel, two small components. No new dependencies (see Alternatives & Decisions). |
| P-18 | Modules build standalone | comply | Only the developer-cockpit module changes. Its `npm run typecheck` and `npm test` are run by `spec verify`. |
| P-19 | Documentation follows behaviour | comply | Updates UC-016, the cockpit README's `additionalRoots` section and the oms `cockpit.yaml` comment (see below). |

## Knowledge Base Updates

- `oms-knowledge-base/capabilities/use-cases/UC-016-browse-knowledge.md`: in the developer cockpit
  the person can also browse the knowledge base by folder, with one section per knowledge
  repository (the bundle and the code wiki), as in the KB explorer.
- `oms-knowledge-base/tools/developer-cockpit.md` → Knowledge Base: one section per knowledge base
  in the Folders tree, unavailable roots, ids and paths unchanged (added during implementation).
- Outside the knowledge base, in the same ticket: the developer-cockpit `README.md` `additionalRoots`
  bullet ("shows each one as its own section in the Folders tree; the type view, search and chat
  cover all of them"), and the comment above `additionalRoots` in oms `cockpit.yaml`.
