---
type: workflow
title: Spec-Driven Development Workflow
description: How changes to the OMS are proposed, designed, planned, implemented and verified through spec tickets in specs/. Covers the gates enforced by specs/tools/spec.mjs, the architecture policies P-01 to P-19 and their machine rules, Claude Code skills and hooks, the spec-gates CI job, and the OKF knowledge base that records what was built.
tags: [workflow, spec-driven-development, policies, gates, claude-code, knowledge-base, ci]
sources:
  - id: openwiki-source-1fe463fcf07912e5cdbb5a91
    resource: repo://.claude/settings.json
  - id: openwiki-source-570844fc6f26ffecd0fdcb9a
    resource: repo://.github/workflows/openwiki-wiki-publish.yml
  - id: openwiki-source-869419d728d2df2e5f02aac5
    resource: repo://.github/workflows/spec-gates.yml
  - id: openwiki-source-a2371d6362e5db4bc834ad03
    resource: repo://CLAUDE.md
  - id: openwiki-source-8ca78e5d4d9c6d1486ac7479
    resource: repo://oms-knowledge-base/index.md
  - id: openwiki-source-2d8e00abb0739e42973241b9
    resource: repo://oms-knowledge-base/okf-conventions.md
  - id: openwiki-source-2d80bf6ec21955352d958b4f
    resource: repo://specs/config.json
  - id: openwiki-source-cdeae249cb9a83b1860fc918
    resource: repo://specs/policies/architecture-policies.md
  - id: openwiki-source-d16d2853950721acd60b5268
    resource: repo://specs/policies/rules.json
  - id: openwiki-source-082d575179a0d621e9eacb7a
    resource: repo://specs/project.md
  - id: openwiki-source-041a906960c3a2419b4580ad
    resource: repo://specs/README.md
  - id: openwiki-source-4398e303333347f49ba55f02
    resource: repo://specs/tools/settings-hooks.json
  - id: openwiki-source-f4789cae8e61ac7f6a84f98f
    resource: repo://specs/tools/spec.mjs
generated: { by: "openwiki/0.11.0", at: "2026-12-30T17:27:07.520Z" }
verified:
  - by: openwiki/0.11.0
    at: 2026-12-30T17:27:07.520Z
---

# Spec-Driven Development Workflow

Non-trivial changes go through a **spec ticket**. The process is defined in `specs/README.md` and run
by one dependency-free Node script, `specs/tools/spec.mjs`:

```mermaid
flowchart LR
  t["ticket.md goal"] --> p["proposal.md why + ACs"]
  p --"gate + human approval" --> d["design.md how + every policy ruled"]
  d --"gate + human approval" --> pl["tasks.md test-first tasks"]
  pl --"gate" --> i["implement tasks ticked, policy check"]
  i --"gate" --> v["verification.md reviews + evidence"]
  v --"GOAL MET" --> done["done"] --> a["specs/archive/"]
```

Each arrow is a **gate** the CLI checks. By default a human approves the **proposal**, where *what*
gets built is decided, and the **design**, where *how* is decided before any code exists (SPEC-0153).
Everything after that is checked by evidence.

While a stage awaits approval, the requester can also send it back with
`spec request-changes <id> "<feedback>"`. The author revises the document and submits it again.

## Layout

| Path | Contents |
|---|---|
| `specs/changes/SPEC-NNNN-slug/` | Active tickets: `ticket.md`, `proposal.md`, `design.md`, `tasks.md`, `verification.md`, `evidence/` |
| `specs/archive/` | Finished or withdrawn tickets: the decision record |
| `specs/templates/` | Document templates |
| `specs/policies/architecture-policies.md` | Policies **P-01…P-19** |
| `specs/policies/rules.json` | Machine-checkable rules behind the policies |
| `specs/config.json` | Project name and id prefix, approvals, autopilot limits, git behaviour, per-module verify commands, inputs and contract impacts, the paths that need a security review (`reviews.securityPaths`), and the hook deny rules (`hooks.deny`) |
| `specs/project.md` | This repository's guide for the skills and the reviewer: what to read first and OMS-specific rules, kept out of the generic skills (SPEC-0086) |
| `specs/tools/*.test.mjs` | The CLI's own tests (`node --test`, module `spec-tooling`) |
| `specs/tools/reviewer-eval.mjs` | Measures how many seeded defects the reviewer agent finds (SPEC-0161). It gates nothing |
| `.claude/skills/spec-*/SKILL.md` | The agent's playbook for each stage |
| `.claude/agents/spec-reviewer.md` | Read-only independent reviewer used at verify |

Ticket ids in code comments (`SPEC-0047`, …) refer to these folders. That is how to find out *why*
something is the way it is. Archived tickets are in `specs/archive`, and older active ones remain in
`specs/changes`.

## Gates

| Document | Gate requires |
|---|---|
| `ticket.md` | A stated goal. Frontmatter holds status, modules and approvals. The body ends with an audit log |
| `proposal.md` | All sections filled, at least one `**AC-n**`, no `[open]` questions, modules set |
| `design.md` | Every AC in the Test Strategy. **Every policy ruled** `comply`, `n/a` or `exception` with a justification |
| `tasks.md` | Every task has a `verify:` line. Every AC is covered by a task |
| implementation | All tasks ticked. The policy check on the diff passes |
| `verification.md` | Every AC PASS with evidence, every policy reviewed, a complete `## Reviews` record, a fresh passing `evidence/last-run.json`, and `Verdict: GOAL MET` |

Any remaining `<!-- FILL … -->` marker fails every gate. A design that declares a policy
`exception` **always** needs human approval.

### What "done" means

Four kinds of evidence are required:

1. **Reviews of the finished diff**, before the full run, so that a confirmed finding does not cost
   a second run (SPEC-0156):
   - a code review, which looks for bugs;
   - a security review, when the diff touches a path in `reviews.securityPaths`;
   - an acceptance review by the `spec-reviewer` agent, which has fresh context, read-only tools, and
     a brief to find reasons the ticket is *not* done.

   Each finding is recorded in `verification.md` as fixed, or as rejected with a reason.
2. **Machine evidence.** `spec verify` runs the policy rules plus the build and tests of every
   affected module. That includes consumers of a changed contract, from `impacts` in `config.json`;
   see [Testing Strategy](../testing/testing-strategy.md). The result is stored with a **content
   fingerprint** per module, and any later change to a module makes its result stale.
3. **Traceability.** Each AC is traced from proposal, to design test strategy, to task, to a cited
   passing test.
4. **Goal assessment** against the requester's original words in `ticket.md`.

### Running a verification

- **Re-runs are partial** (SPEC-0155). A second `spec verify` runs only the modules whose files or
  declared `inputs` changed, and their consumers. `--all` runs everything again.
- **Modules run side by side**, two at a time by default. The Gradle modules share a lock and never
  overlap.
- **Runs queue** (SPEC-0158). A run waits for another run that uses the same module or lock. oms-core
  is marked `heavy`, so only one run on the machine tests it at a time. `--no-wait` exits with code 4
  instead of waiting.
- **Progress is visible** (SPEC-0154). `spec status` shows the running command and its usual
  duration. The agent announces its own steps, such as `code-review` or `write-up`, with `spec step`.

## CLI

```bash
node specs/tools/spec.mjs help
node specs/tools/spec.mjs list [--all] [--json]
node specs/tools/spec.mjs status SPEC-0080 [--json]
node specs/tools/spec.mjs gate SPEC-0080 [stage] [--json] [--draft <file> < text]
node specs/tools/spec.mjs check [--all]          # policy rules on the change (or whole repo)
node specs/tools/spec.mjs verify SPEC-0080       # machine evidence
node specs/tools/spec.mjs ci --base origin/main  # what CI runs
```

Other commands are `new`, `advance`, `reopen`, `block`/`unblock`, `wait`, `autopilot`, `set`,
`note`, `step`, `stats`, `archive`, and the human-only `approve`, `request-changes` and `withdraw`.
**Agents never run the human-only commands.** A withdrawn ticket keeps its stage and reason and moves
to the archive at once. `stats` reports lead times, waits, reopens and command durations over all
tickets (SPEC-0160).

## Policies

`architecture-policies.md` groups the rules:

| Group | Policies |
|---|---|
| Contracts | P-01 contracts only in oms-contracts, P-02 spec before code with generated models, P-03 never edit generated code, P-04 compatible evolution |
| Event sourcing and data | P-05 every change in the event log, P-06 Kafka only through the outbox, P-07 schema changes as new Liquibase changesets, P-08 explicit concurrency and idempotency |
| Structure | P-09 commands and queries separate, P-10 transitions through state machine and task pipeline, P-11 layering and conventions, P-12 Jackson 3 only, P-13 errors and validation per the framework |
| Quality | P-14 test first with every AC proven, P-15 observability, P-16 security, P-17 simplicity and dependencies, P-18 modules build standalone, P-19 documentation follows behaviour |

`rules.json` automates some of them with rule types `forbid-path`, `forbid-pattern` (added lines
only), `immutable` (for example, applied changelogs), `warn-on-change` and `require-change`. For
example, R01 forbids `*/src/main/{openapi,avro}` outside oms-contracts, and R02 forbids hand-written
classes in the generated model packages. ArchUnit tests in oms-core check P-06, P-09, P-10 and P-11 in
the build (SPEC-0109). See [Testing Strategy](../testing/testing-strategy.md).

`spec check` only examines the diff from the base branch, so existing debt does not block a ticket.
`spec check --all` audits everything.

The wiki pages for each subsystem describe how these policies show up in code. Examples are the
outbox for P-06, the event log for P-05 and P-08, and the pipelines for P-10.

## Claude Code integration

- **Skills:** `/spec-new`, `/spec-propose`, `/spec-design`, `/spec-plan`, `/spec-implement`,
  `/spec-verify`, `/spec-archive`, and `/spec-run` for autopilot to done, stopping at approval gates.
- **Hooks.** Two hooks run `node specs/tools/spec.mjs hook pre-tool|stop`:
  - The PreToolUse hook always blocks the paths in `config.json` → `hooks.deny` (in oms: anything
    under `build/generated*`, P-03, and `src/main/{openapi,avro}` outside oms-contracts, P-01), edits
    to `ticket.md` and `evidence/`, and an agent's `approve`, `request-changes` and `withdraw`. It also
    refuses one command that both ticks a task and runs `spec advance` (SPEC-0177). On autopilot it
    also blocks the rules marked `early` (code in the ticket's `oms-*` modules) until the plan gate
    passes, and edits to policies, templates, tools and config.
  - The Stop hook keeps an autopilot agent working until the ticket is done, awaiting approval or
    blocked.
  - A ticket on autopilot has an **owning session** (SPEC-0157). The Stop hook and the `early` rules
    act on that session only, so other sessions in the same checkout are not held.

  They are registered in the committed **`.claude/settings.json`** (SPEC-0081), so every clone and
  session gets them. `specs/tools/settings-hooks.json` is the reference copy, and
  `tools/spec-hooks/check-hooks.test.mjs` fails if the two differ. The hooks are guardrails against
  drift, not a security boundary.
- `config.json` sets `git.branchPerTicket: false` and `git.commitPerTask: false`. Work happens on
  `main`. A finished ticket is committed and pushed before the next one starts, one ticket per commit.

## Tickets in several repositories (SPEC-0086)

Each repository owns its tickets: `SPEC-nnnn` here (the oms modules and the spec tooling),
`DC-nnnn` in developer-cockpit and `KS-nnnn` in knowledge-server. The engine (`spec.mjs`, templates,
skills, reviewer agent and hook block) is developed here and installed into sibling checkouts:

```bash
node specs/tools/spec.mjs install ../developer-cockpit --prefix DC --project "Developer Cockpit"
node specs/tools/spec.mjs install ../developer-cockpit --check   # exit 1 lists drifted files
```

`install` overwrites the engine files and writes a repository's `config.json`, policies,
`project.md` and README only when missing. Gates, `spec check` and the evidence fingerprint all use
the git diff of the repository the ticket lives in. Older cockpit tickets (SPEC-0002 … SPEC-0085)
stay in this archive as history.

## CI

`.github/workflows/spec-gates.yml` runs `node specs/tools/spec.mjs ci --base origin/<base>`, which
applies the policy rules to the diff and re-checks the gates active tickets have passed. It triggers
**on pull requests only**. The repository currently works directly on `main` without PRs, so this
job does not run on normal pushes. `.github/workflows/build.yml` runs the builds and tests on every push
to `main`; see [Testing Strategy](../testing/testing-strategy.md).

Two more workflows look after this wiki and are not part of the spec workflow.
`openwiki-update.yml` regenerates it and opens a pull request. `openwiki-wiki-publish.yml` publishes it to the
repository's GitHub wiki when `openwiki/` changes on `main` (SPEC-0152).

## The knowledge base

`oms-knowledge-base/` is the project's long-lived documentation. It is an **Open Knowledge Format
v0.2** bundle; start at `oms-knowledge-base/index.md`. Its sections are:

- capabilities and requirements;
- domain model and concepts;
- core framework;
- architecture: context, concepts, ADRs, patterns, technical debt;
- infrastructure, UI, tools, and delivery (including the team manifesto);
- the semantic layer, which says how the knowledge base is organised and checked.

Policy P-19 requires the knowledge base to be updated **in the ticket that changes the behaviour**,
not afterwards. The procedure (`CLAUDE.md`):

1. List the affected pages in `design.md` → Knowledge Base Updates, give each a task in `tasks.md`,
   and add `oms-knowledge-base` to the ticket's modules, so `spec verify` checks them (SPEC-0121).
2. Edit the existing page — one topic has one page — and set `updated` in its front matter. For a
   new page, follow `oms-knowledge-base/okf-conventions.md` (document type from its controlled
   vocabulary and the required front matter) and link it from the folder's `index.md`. A moved page
   keeps its old id in `aliases`; a superseded page is deleted, and git keeps its history.
3. For a notable change, add an entry under today's date at the top of `oms-knowledge-base/log.md`.
4. Run both checks from the repository root:

```bash
node tools/okf-check/okf-check.mjs oms-knowledge-base
node tools/docs-check/docs-check.mjs
```

`okf-check` validates the OKF bundle: document types, required metadata, lifecycle (`draft` /
`stable` / `deprecated`), `aliases` for moved pages, code-reference drift and age warnings.
`docs-check` validates the documentation references. Both run as part of the `oms-knowledge-base`
module in `spec verify`.

AI assistants read the knowledge base through the **knowledge server** (`kb-server`, MCP
`http://localhost:8091/mcp`, registered as `knowledge` in `.mcp.json`), which lives in its own
repository, `knowledge-server`. Its retrieval quality for this knowledge base is measured with
`tools/retrieval-evals/oms-golden-queries.yaml`. See
[Mission Control and Developer Tools](../tools/mission-control-and-dev-tools.md).

This OpenWiki is generated from source and complements the knowledge base. The knowledge base holds
intent, requirements and decisions. The wiki describes how the code currently behaves.
