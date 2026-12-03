# Proposal — SPEC-0086: Support tickets for multiple repositories

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

The work is now spread over three GitHub repositories: `tbaderts/oms`,
`tbaderts/developer-cockpit` and `tbaderts/knowledge-server`. The spec-driven workflow exists in
only one of them. `oms/specs/` holds the CLI (`specs/tools/spec.mjs`), the templates, the
OMS architecture policies, the `spec-*` skills and the Claude Code hooks.

SPEC-0083 to SPEC-0085 showed what that costs for cockpit work:
- **Registration.** The `developer-cockpit` module had been removed from `oms/specs/config.json`
  when the cockpit moved out (`edd672d`), so `spec new` rejected it. It was re-added with
  `cwd: ../developer-cockpit` as a stopgap.
- **Policy check.** `spec check` / `spec verify` look only at the **oms** git diff. The cockpit
  code was outside the automated check and had to be reviewed by hand (SPEC-0083 verification,
  Follow-ups).
- **Policies.** Every cockpit design and verification rules on 19 **OMS** policies (contracts,
  Liquibase, Kafka outbox, Jackson 3, …), and almost all of them are `n/a`. The cockpit's real
  rules are written nowhere the gates can see: project-neutral source (`noProjectSpecifics.test.ts`),
  typed IPC results that never throw, tests next to code.
- **Commits.** One ticket's change lands in two repositories: code in `developer-cockpit`, and
  ticket and docs in `oms`. Tickets about the cockpit are kept in the OMS repository's history.
- **knowledge-server** (`kb-server` Gradle/Java, `kb-explorer` npm/React) has no module and no
  tickets at all.

The cockpit is already built for several projects. It is a generic tool configured by a project's
`cockpit.yaml` (SPEC-0076), and it runs whichever spec CLI that file names (`specs.cli`). But it
works on **one workspace root at a time**, changed only by editing a path in Settings. It also
recognises only ticket ids of the form `SPEC-nnnn` (`SpecTicketsService.ts` `ID_PATTERN`,
`stores/specTickets.ts`).

The goal asks for oms, developer-cockpit and knowledge-server tickets, and for a way in the cockpit
to "select which github repo we are targeting".

## What Changes

**Each repository owns its tickets.** The repository that a change lands in holds the ticket. In
outline:

- **The spec CLI becomes project-neutral.** What is OMS-specific moves from the code into
  `specs/config.json`, so the same `spec.mjs` serves all three repositories:
  - the ticket id prefix (`idPrefix`: oms keeps `SPEC`; the cockpit uses `DC`, knowledge-server
    `KS`);
  - the PreToolUse hook's protected paths (generated code, the contracts folder, module code
    before the plan gate).
  The OMS behaviour does not change.
- **One source of the tooling, installed into each repository.** The engine (`specs/tools/`), the
  templates, the `spec-*` skills and the hook settings are kept in oms. A new
  `spec install <repo>` copies them into another repository, without touching that repository's
  own `config.json` and policies. `spec install --check <repo>` reports a copy that has drifted.
- **developer-cockpit and knowledge-server get their own `specs/`.**
  - Each has a `config.json` with its id prefix and modules:
    - developer-cockpit: one module, verified with `npm run typecheck` and `npm test`;
    - knowledge-server: `kb-server`, verified with `./gradlew check`, and `kb-explorer`, verified
      with `npm test`.
  - Each has its own short **architecture policies** with the rules that really apply there.
  - Each has a `cockpit.yaml`, so the cockpit can open it as a project.
  - Their gates check their own git diff.
- **The cockpit can switch between repositories.**
  - A workspace selector lists the known repositories: each one's project name (from
    `cockpit.yaml`) and GitHub repository (`owner/name`, from the `origin` remote).
  - It offers the workspaces saved in Settings, plus sibling folders of the current workspace that
    contain a `cockpit.yaml`.
  - Picking one switches the workspace root, every view reloads for it (Spec Tickets shows that
    repository's tickets), and the choice is remembered.
- **The cockpit accepts any `<PREFIX>-nnnn` ticket id,** not only `SPEC-nnnn`.
- **oms stops hosting cockpit tickets.** After SPEC-0085 (in flight, in oms) is done, new cockpit
  work is ticketed in the cockpit repository.

## Scope

### In scope

- `oms/specs/tools/spec.mjs`:
  - an `idPrefix` setting;
  - hook rules read from config;
  - neutral help text;
  - the `install` and `install --check` commands;
  - tests for them.
- `oms/specs/config.json`: the OMS hook rules, so the OMS behaviour stays as it is.
- `developer-cockpit` and `knowledge-server`: an installed `specs/` with their own `config.json`,
  `policies/architecture-policies.md` and `rules.json`, the `.claude` skills and hooks, and a
  `cockpit.yaml`.
- The cockpit: the workspace selector, sibling discovery, the GitHub repo from `origin`, and
  ticket ids with any prefix. Tests for each.
- Docs: `specs/README.md` (multi-repo section), the cockpit README, and
  `oms-knowledge-base/tools/developer-cockpit.md` and `delivery/` where the spec workflow is
  described.

### Out of scope

- **One combined ticket list across all repositories.** The cockpit shows the selected
  repository's tickets; a cross-repo portfolio is a follow-up.
- **Tickets that span repositories,** for example a contract change in oms together with its use
  in the cockpit. Each repository's part is its own ticket, and the tickets link to each other in
  their prose.
- **Moving the finished cockpit tickets (SPEC-0002 to SPEC-0084) out of the oms archive.** They
  stay where they are as history. SPEC-0085 finishes in oms.
- **Publishing the tooling as an npm package** or moving its source out of oms (see Open Questions).
- **Creating GitHub repositories, cloning, or any GitHub API call.** The repo name is read from the
  local `origin` remote only.

## Acceptance Criteria

- **AC-1** — Given a repository whose `specs/config.json` has `"idPrefix": "DC"` and no tickets,
  when `spec new "X" --type feature --modules developer-cockpit` runs, then it creates `DC-0001`.
  Given oms's config, which has no `idPrefix`, the next ticket is still `SPEC-nnnn`, and
  `spec list --all` lists the existing oms tickets exactly as before.
- **AC-2** — Given oms's `specs/config.json`, when the PreToolUse hook sees an edit to a generated
  file, to `<module>/src/main/openapi/…` outside `oms-contracts`, or to `oms-core/…` before the
  plan gate, then it denies it with the same P-01/P-03 messages as today. Given a repository whose
  config declares no such rules (e.g. developer-cockpit), the same kind of edit is allowed.
- **AC-3** — Given an empty target repository, when `spec install <target>` runs, then the target
  gets `specs/tools/spec.mjs`, `specs/templates/`, `.claude/skills/spec-*` and the hook settings,
  plus starter files (`specs/config.json`, `specs/policies/architecture-policies.md`, `rules.json`,
  `specs/README.md`) only where missing. Run again, it doesn't touch the target's own config or
  policies. `spec install --check <target>` exits 0 for a fresh copy and 1, naming the file, when a
  copied engine file differs.
- **AC-4** — Given the developer-cockpit repository after this ticket, when
  `node specs/tools/spec.mjs new "…" --type fix --modules developer-cockpit` runs there and the
  ticket goes through its gates, then:
  - the ids are `DC-nnnn`;
  - the design's Policy Compliance lists the cockpit's own policies, not the OMS ones;
  - `spec verify` runs `npm run typecheck` and `npm test` in that repository;
  - its policy check reports the cockpit repository's git diff.
- **AC-5** — Given the knowledge-server repository after this ticket, when `spec new` and
  `spec verify` run there for module `kb-explorer` or `kb-server`, then the ids are `KS-nnnn`, and
  verify runs that module's own checks (`npm test` in `kb-explorer`, `./gradlew check` in
  `kb-server`) in that repository.
- **AC-6** — Given the cockpit with saved workspaces oms, developer-cockpit and knowledge-server,
  when the user opens the workspace selector, then each workspace is listed with its project name
  and its GitHub repository (`tbaderts/oms`, `tbaderts/developer-cockpit`,
  `tbaderts/knowledge-server`). Picking developer-cockpit makes it the workspace root, the Spec
  Tickets view lists `DC-…` tickets, and after a restart developer-cockpit is still selected.
- **AC-7** — Given the current workspace is `…/workspace/oms`, and its siblings `developer-cockpit`
  and `knowledge-server` contain a `cockpit.yaml`, when the selector opens, then both siblings are
  offered even if they are not saved yet. A sibling without `cockpit.yaml` is not offered. A
  workspace whose folder is gone is shown as unavailable and can't be picked.
- **AC-8** — Given a workspace whose tickets use another prefix (`DC-0001`), when the Spec Tickets
  view loads, creates a ticket or runs a stage command, then the ticket is listed, opened and driven
  like a `SPEC-` ticket. In particular, the created ticket's id is picked up from the CLI's
  "Created DC-0001" line.
- **AC-9** — Given SPEC-0085 is done, when this ticket is verified, then:
  - `specs/README.md` says where each repository's tickets live and how to install or refresh the
    tooling;
  - new developer-cockpit work is ticketed in that repository;
  - `spec ci` passes in oms;
  - the oms `developer-cockpit` module entry is either removed, or kept with a follow-up in
    verification.md to remove it once no unarchived oms ticket lists the module.
  (Revised at verify: SPEC-0083 … SPEC-0086 themselves list the module, and `spec ci` re-gates
  every unarchived ticket and fails on an unknown module, so the entry cannot go before they are
  archived.)

## Impact

| Area | Impact |
|---|---|
| Modules | oms spec tooling (`specs/tools`, `specs/config.json`, `.claude/skills/spec-*`, `specs/README.md`); developer-cockpit (workspace selector, ticket ids, plus its new `specs/`, `.claude/`, `cockpit.yaml`); knowledge-server (new `specs/`, `.claude/`, `cockpit.yaml`); oms-knowledge-base (cockpit tool page, delivery docs) |
| Contracts (OpenAPI / Avro) | none |
| Data (tables, migrations) | none. Two optional settings are added to the cockpit's local settings (the saved workspaces). |
| Events / Kafka topics | none |
| Consumers (oms-ui, downstream) | **The process changes for whoever writes tickets.** Cockpit and knowledge-server work is ticketed in those repositories from now on. oms tickets and the OMS gates are unchanged. |
| Knowledge base | `oms-knowledge-base/tools/developer-cockpit.md` (workspace selector), `oms-knowledge-base/delivery/` pages on the spec workflow, and `specs/README.md` |

## Open Questions

- [resolved] One central ticket store in oms with repository-aware modules, or tickets in each
  repository? → assumption: **in each repository.** The ticket then lives, is committed and is
  checked where the code is. The gates see the right diff, the policies fit, and the history stays
  in the right repository. The central option keeps one list but splits every change across two
  repositories and keeps OMS policies on non-OMS code. **Please confirm. This is the main decision
  of this ticket.**
- [resolved] Where does the shared tooling's source live? → assumption: in oms for now, copied out
  by `spec install`, with `install --check` against drift. Moving it to its own repository or an
  npm package later is easy and can be its own ticket.
- [resolved] Ticket id prefixes? → assumption: `SPEC` (oms, unchanged), `DC` (developer-cockpit),
  `KS` (knowledge-server), so an id says which repository it belongs to.
- [resolved] What does "select which github repo" mean in the cockpit? → assumption: switching the
  cockpit's workspace between local checkouts, each labelled with its GitHub `owner/name` from
  `origin`. No GitHub API calls, cloning or remote browsing.
- [deferred] A combined ticket list across repositories in the cockpit → safe to defer. Each
  repository's list works on its own, and the selector switches between them in one click.
