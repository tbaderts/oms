# Proposal — SPEC-0083: Show each knowledge base as separate tree

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

The developer cockpit can read more than one knowledge base. The project file names a main root
(`knowledgeBase.root`, `oms-knowledge-base` for the OMS) and any number of `additionalRoots`
(`openwiki` for the OMS, added in developer-cockpit `ae647ab`). Today the Knowledge Base view's
Folders tree mixes them together: `KbService.getCategories()` lists the main bundle's top-level
folders (`architecture`, `capabilities`, `domain`, …) and each additional root (`openwiki`) as
siblings in one flat list, with the main bundle's own root files in a folder called `root`. Nothing
shows that `openwiki` is a separate knowledge repository rather than another folder of
`oms-knowledge-base`, and nothing names the main bundle. A root whose folder is missing (for
example `openwiki/` before the wiki is generated) simply does not appear.

kb-explorer (knowledge-server repo, `TreeView.tsx` → `RepositoryView`) already solves this: with
several repositories, its folder view shows one collapsible section per repository, titled with the
repository name, each holding that repository's own folder tree. With only one, it shows the plain
tree. A repository whose folder is missing is listed greyed out as "unavailable". The goal asks the
cockpit to work the same way. If we do nothing, the cockpit's tree becomes harder to read with every
root added, and it doesn't match the explorer people use alongside it (UC-016).

## What Changes

- In the Knowledge Base view's **Folders** tree, when the project has additional roots, each
  knowledge base gets its own collapsible section, headed by its name and expanded by default: the
  main root first (named after its folder, e.g. `oms-knowledge-base`), then each additional root in
  project-file order.
- Each section holds that knowledge base's folder tree, with the folder at the base of the tree
  removed. A section shows `openwiki`'s folders, not an `openwiki` folder containing them. The main
  bundle's root-level files stay in that section's `root` folder.
- A configured knowledge base whose folder does not exist is still listed, but disabled and marked
  "unavailable", with nothing under it.
- With no additional roots, the Folders tree looks exactly as it does today, with no section header.
- Documents keep their current paths (`openwiki/quickstart.md`, `domain/model/order.md`), so opening
  a document, KB chat citations and links behave as before.

## Scope

### In scope

- The cockpit's main-process tree data (`KbService` / `kb:getCategories`, or a new IPC call) grouped
  by knowledge base, plus each base's availability.
- The renderer's Folders tree (`KbTree` / `CategoryTree`) showing one section per knowledge base.
- Unit tests for the service and the renderer tree.

### Out of scope

- The **Types** view. kb-explorer groups types across all repositories, and the cockpit keeps doing
  that.
- Search, the KB chat, the health/okf-check panel and the Requirements view. These stay as they are.
- Filters by status or trust (kb-explorer has them; the cockpit doesn't, and adding them is a
  separate change).
- Changing how roots are configured in `cockpit.yaml`, or document path conventions.
- kb-explorer and kb-server themselves.

## Acceptance Criteria

- **AC-1** — Given a cockpit project with main root `oms-knowledge-base` and one additional root
  `openwiki`, both present on disk, when the Knowledge Base view shows the Folders tree, then it
  shows exactly two top-level sections, `oms-knowledge-base` then `openwiki`, each expanded.
  `oms-knowledge-base` lists the main bundle's top-level folders (and its `root` folder, if it has
  root-level documents) and does not contain an `openwiki` folder. `openwiki` lists the wiki's own
  top-level folders and documents.
- **AC-2** — Given the project from AC-1, when the user expands a folder inside the `openwiki`
  section and clicks a document, then that document opens. Its path is the same as before this
  change (`openwiki/<path>`), so its content is the file from the `openwiki` folder.
- **AC-3** — Given the project from AC-1, when the user clicks the `openwiki` section header, then
  the section collapses and its folders are hidden, while the `oms-knowledge-base` section stays
  expanded. Clicking it again expands it.
- **AC-4** — Given a project whose additional root `openwiki` is configured but whose folder does
  not exist, when the Folders tree is shown, then an `openwiki` entry is listed after
  `oms-knowledge-base`. It is disabled (`aria-disabled="true"`, not expandable), labelled
  "unavailable", and lists no folders or documents.
- **AC-5** — Given a project with no additional roots, when the Folders tree is shown, then there is
  no knowledge-base section header, and the top-level entries are the main bundle's top-level
  folders, as before this change.
- **AC-6** — Given the project from AC-1, when the folder counts are shown, then each section header
  shows the number of documents in that knowledge base (index.md and log.md not counted), and the
  two counts add up to the total number of documents the service scanned.

## Impact

| Area | Impact |
|---|---|
| Modules | developer-cockpit (main-process `KbService` + `kb.ipc.ts`, preload API, shared `kb` types, renderer `KbTree`/`CategoryTree`, tests) |
| Contracts (OpenAPI / Avro) | none |
| Data (tables, migrations) | none |
| Events / Kafka topics | none |
| Consumers (oms-ui, downstream) | none. Only the cockpit renderer reads this IPC data. |
| Knowledge base | `capabilities/use-cases/UC-016-browse-knowledge.md`: mention that the cockpit's folder tree also shows one section per knowledge repository |

## Open Questions

- [resolved] Should the Types view also be split per knowledge base? → assumption: no. Follow
  kb-explorer, which splits only the folder view. Splitting Types later is a small change if wanted.
- [resolved] What is the main root's section called? → assumption: the last folder name of
  `knowledgeBase.root` (`oms-knowledge-base`), the same name kb-server uses for that repository.
- [resolved] Should sections start expanded or collapsed? → assumption: expanded, as in kb-explorer.
  Collapse state does not need to persist between sessions.
- [resolved] Single knowledge base: show a header anyway? → assumption: no. Keep today's tree, as
  kb-explorer does with one repository.
