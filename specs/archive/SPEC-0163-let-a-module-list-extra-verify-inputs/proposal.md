# Proposal — SPEC-0163: Let a module list extra verify inputs

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

Since SPEC-0155 `spec verify` keeps evidence per module. A module's commands run again only when
its fingerprint changed, and the fingerprint covers the files in the module's folders: the folder
with the module's name and its `cwd`. Some verify commands read files outside those folders:

| Module | Its folders | Files its commands read outside them |
|---|---|---|
| spec-tooling | `spec-tooling`, `specs/tools` | `specs/config.json` (the engine's tests check the configuration of this repository) |
| oms-knowledge-base | `oms-knowledge-base` | `tools/okf-check/` and `tools/docs-check/`: all five of its commands run the checkers and their tests from there |

A change to one of those files changes what the commands do, but not the module's fingerprint. So
`spec verify` reuses the module's earlier pass, the verify gate accepts the evidence as current,
and the commands that would have shown a failure did not run. Today the only answer is to know
this and pass `--all`, which runs every module of the ticket, the long ones included.

Who is affected: every ticket that changes `specs/config.json` or one of the checkers, and
whoever trusts a ticket's `pass`. If nothing is done, such a ticket can reach `done` on evidence
from before its change.

## What Changes

- A module in `specs/config.json` can list **inputs**: files and folders of the repository,
  outside its own folders, that its verify commands read.
- A module's inputs count like its own files. A change to one runs the module's commands again in
  the next `spec verify`, and until then the ticket's evidence for that module is stale.
- This repository declares the inputs of spec-tooling and oms-knowledge-base named in the table.
- A module without inputs behaves as today, and its existing evidence stays valid.

## Scope

### In scope

- The `inputs` setting, its effect on reuse in `spec verify` and on the freshness of evidence
  (verify gate, `spec status`, `spec ci`).
- The inputs of spec-tooling and oms-knowledge-base in this repository's `specs/config.json`.
- The description in `specs/README.md`, tests in the engine's suite, and the installed copies of
  the engine in developer-cockpit and knowledge-server.

### Out of scope

- Finding out by itself which files a command reads. Inputs are declared by hand.
- The hook rules that use a module's folders (the early block before the plan gate) and the
  policy check. Inputs do not widen them.
- Inputs of the other modules of this repository, and of the sibling repositories' own modules.
  They are added when someone finds one.
- Files outside the repository as inputs. A module whose `cwd` is a sibling checkout keeps
  working as today.

## Acceptance Criteria

- **AC-1** — Given a ticket whose module `m` passed in the last run and lists the file `f`
  outside its folders as an input, when `f` is changed and `spec verify <id>` runs, then the
  commands of `m` run again and `m` is not reported as reused.
- **AC-2** — Given the ticket of AC-1 with two modules where only `m` lists `f`, when `f` is
  changed and `spec verify <id>` runs, then the other module is reused.
- **AC-3** — Given a ticket at verify with passing evidence, when an input of one of its modules
  is changed and the verify gate is checked, then the gate fails and names that module as stale,
  and `spec status <id> --json` lists it under `staleModules`.
- **AC-4** — Given a module that lists a folder as an input, when a file in that folder is
  changed, added without being committed, or deleted, then each of the three makes the module run
  again; a new file that git ignores does not.
- **AC-5** — Given a ticket whose module passed and whose inputs are unchanged, when
  `spec verify <id>` runs, then the module is reused, also after a `git commit` of the same
  content and with different line endings in an input.
- **AC-6** — Given passing evidence written before this change for a module that lists no inputs,
  when `spec verify <id>` runs with the new engine, then the module is reused.
- **AC-7** — Given a module whose inputs list a path that does not exist, when `spec verify <id>`
  runs, then the run does not fail because of it; when the path appears later, the module runs
  again.
- **AC-8** — Given a module whose inputs list a path outside the repository or an entry that is
  not a string, when `spec verify <id>` runs, then it exits non-zero before any command runs and
  names the module and the entry.
- **AC-9** — Given an input that lies inside `specs/changes` or `specs/archive`, when a ticket's
  documents or evidence change there, then the module does not become stale: ticket folders stay
  outside every fingerprint.
- **AC-10** — Given this repository, when `specs/config.json` is changed, then a ticket with the
  module spec-tooling runs its commands again; and when a file under `tools/okf-check` or
  `tools/docs-check` is changed, then a ticket with the module oms-knowledge-base runs its
  commands again.
- **AC-11** — Given the sibling repositories developer-cockpit and knowledge-server, when the
  engine has been installed into them after this change, then `spec install <repo> --check`
  reports no drift for both.

## Impact

| Area | Impact |
|---|---|
| Modules | spec-tooling, oms-knowledge-base |
| Contracts (OpenAPI / Avro) | none |
| Data (tables, migrations) | none. `specs/config.json` gains an optional `inputs` list per module |
| Events / Kafka topics | none |
| Consumers (oms-ui, downstream) | none in the OMS. Open tickets with passing evidence for spec-tooling or oms-knowledge-base run those two modules once more, because their fingerprints now include the inputs |
| Knowledge base | none in `oms-knowledge-base`. `specs/README.md` describes `inputs` where it describes modules and evidence |

## Open Questions

- [resolved] Should an ignored file count when it is named as an input? → assumption: no. Inputs
  follow the rule of the module's own folders (tracked files, and untracked files that git does
  not ignore), so one rule decides what a fingerprint covers.
- [resolved] Is a missing input an error? → assumption: no. A listed folder can be empty or not
  yet created in a fresh checkout, and a typo is found by AC-10's kind of test in the repository
  that declares it.
- [deferred] Whether an entry may be a pattern (`tools/*-check/**`) or only a file or folder →
  design. The criteria hold for both.
- [deferred] Further inputs of the two modules, for example the templates and skills that
  `spec install` copies, or the documents outside `oms-knowledge-base` that docs-check reads →
  design lists them after reading each command; AC-10 names the minimum.
