# Design — SPEC-0163: Let a module list extra verify inputs

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

Everything below is in `specs/tools/spec.mjs`.

- **`moduleFolders(m)`** returns a module's folders: its name and its `cwd`, relative to the
  repository.
- **`fingerprint(mods)`** hashes, for each module in sorted order, `module <m>\0` and then every
  file in those folders, each as path plus content.
  - Files are listed with `git ls-files -co --exclude-standard -- <folder> :(exclude)specs/changes :(exclude)specs/archive`,
    so tracked files and untracked files that git does not ignore count, and ticket folders never do.
  - Folders outside the repository are listed by their own git.
  - Content is read as latin1 with `\r` removed, so the hash survives a `git commit` and
    line-ending changes.
  - Files that are listed but missing (tracked, deleted in the working tree) are skipped.
- **`fingerprint([m])` feeds three places** since SPEC-0155:
  - `modulesToRun`, for reuse in `cmdVerify`;
  - `moduleFp`, taken when the module's commands end;
  - `evidenceFreshness`, used by the verify gate, `spec status` and `spec ci`.

  A module's fingerprint therefore decides reuse and staleness everywhere.
- **Who uses `moduleFolders` besides the fingerprint:** the early hook block (`hooks.deny`
  rules with `early`) and nothing else. Inputs must not reach it (proposal, out of scope).
- **This repository's two modules:**
  - spec-tooling: `{"cwd": "specs/tools", "verify": ["node --test"]}`;
  - oms-knowledge-base: five commands that run `../tools/okf-check/*` and `../tools/docs-check/*`.

What the spec-tooling tests read outside `specs/tools`:
- `specs/config.json`, `specs/README.md`, `specs/project.md`, `specs/docs/01-spec-driven-process.md`;
- `specs/templates/` and `specs/policies/` (copied into every temp repository by `repoWith`);
- `.claude/skills/` and `.claude/agents/spec-reviewer.md`;
- `oms-knowledge-base/delivery/spec-driven-development.md`;
- `oms-ui/frontend/package.json` and `eslint.config.mjs` (the SPEC-0126 lint test);
- `.github/workflows/`, `oms-knowledge-base/delivery/ci-cd.md` and
  `oms-knowledge-base/architecture/technical-debt/technical-debt-register.md`
  (`ci-workflow.test.mjs`, SPEC-0096 and SPEC-0115);
- the sibling checkouts (outside the repository).

The closest example is `cwd`: a per-module path in `specs/config.json` that `moduleFolders`
resolves. The README section "Re-running a verification" currently says to use `--all` for these
cases.

## Approach

**Config.** A module may carry `inputs`: an array of paths relative to the repository root, each
naming a file or a folder. Entries are taken literally (no patterns, see D1).

```json
"spec-tooling": {
  "cwd": "specs/tools",
  "verify": ["node --test"],
  "inputs": ["specs/config.json", "specs/README.md", "specs/project.md", "specs/docs",
             "specs/templates", "specs/policies", ".claude/skills", ".claude/agents/spec-reviewer.md",
             "oms-knowledge-base/delivery/spec-driven-development.md",
             "oms-ui/frontend/package.json", "oms-ui/frontend/eslint.config.mjs",
             ".github/workflows", "oms-knowledge-base/delivery/ci-cd.md",
             "oms-knowledge-base/architecture/technical-debt/technical-debt-register.md"]
},
"oms-knowledge-base": { "verify": [ … unchanged … ], "inputs": ["tools/okf-check", "tools/docs-check"] }
```

The lists above are the first version. D5 has the final ones, extended after the review.

**Engine.** (The final code lists files with `-z`, see D7.)

```js
/** A module's declared inputs (SPEC-0163): valid entries, relative to the repository, '/'-separated. */
function moduleInputs(m) {
  const list = CONFIG.modules[m]?.inputs;
  return Array.isArray(list) ? list.filter(e => inputError(e) === null).map(e => path.relative(ROOT, path.resolve(ROOT, e)).replace(/\\/g, '/')) : [];
}
/** Why an entry of `inputs` is not usable, or null. */
function inputError(e) {
  if (typeof e !== 'string' || !e.trim()) return 'is not a path';
  if (path.isAbsolute(e)) return 'is not relative to the repository';
  const rel = path.relative(ROOT, path.resolve(ROOT, e));
  if (rel.startsWith('..') || path.isAbsolute(rel)) return 'is outside the repository';
  return null;
}
```

- **`fingerprint`:** after a module's folders are listed, its inputs are listed in one more call,
  into the same `files` map (so a file that is both in a folder and an input counts once):

  ```js
  const inputs = moduleInputs(m);
  if (inputs.length) {
    const listed = git(['ls-files', '-co', '--exclude-standard', '--', ...inputs.map(p => `:(literal)${p}`), ...notTickets], { allowFail: true });
    for (const f of nonEmptyLines(listed || '')) files.set(f, path.join(ROOT, f));
  }
  ```

  - A module without inputs makes no extra call and hashes exactly as before, so evidence written
    before this change stays valid (AC-6).
  - A missing path is simply not listed by git (AC-7). When it appears, its files enter the hash
    (AC-7).
  - A tracked, deleted file is listed with `-c` but skipped by the existing `isFile` check, which
    changes the hash. An added untracked file is listed with `-o`. An ignored file is not listed
    (AC-4).
  - `notTickets` excludes `specs/changes` and `specs/archive` even when an input contains them
    (AC-9).
  - Content is read as today, without `\r` (AC-5).
- **Validation before any command runs (AC-8).** At the start of `cmdVerify`, after the modules
  are known and before the plan runs, the engine checks every entry of every module of the run:

  ```js
  for (const m of mods) for (const e of (Array.isArray(CONFIG.modules[m]?.inputs) ? CONFIG.modules[m].inputs : [])) {
    const why = inputError(e);
    if (why) fail(`module ${m}: input ${JSON.stringify(e)} ${why} (specs/config.json → modules.${m}.inputs)`);
  }
  if (CONFIG.modules[m]?.inputs !== undefined && !Array.isArray(…)) fail(`module ${m}: inputs must be a list of paths`)
  ```

  The fingerprint helpers skip invalid entries instead of failing, so `spec status` and the gate
  never crash on a bad config. `spec verify` is the place that reports it.
- **Nothing else changes.** Reuse (AC-1, AC-2) and staleness (AC-3) follow from the fingerprint.
  `modulesToRun` and `evidenceFreshness` are untouched. `moduleFolders` is untouched, so the hook
  block and the policy check are not widened.

| What Changes (proposal) | Where |
|---|---|
| A module can list inputs | `modules.<m>.inputs` in config; `moduleInputs`, `inputError` |
| Inputs count like its own files: re-run and stale | `fingerprint` lists them into the module's file set |
| This repository declares the inputs | `specs/config.json`: spec-tooling and oms-knowledge-base |
| Without inputs, behaviour and existing evidence unchanged | no extra listing, identical hash |

**Docs.** In `specs/README.md` → "Re-running a verification", the sentence that recommends `--all`
for files outside a module's folders becomes a description of `inputs`, with an example. `--all`
stays the answer for anything not declared, such as the environment and the siblings. The
"Extending → New module" bullet mentions `inputs`.

**Siblings.** `spec install` copies the engine. Their configs gain no inputs (proposal, out of
scope). The README is copied.

## Contract Changes

None for OpenAPI or Avro. `specs/config.json` gains an optional key per module:

```json
"inputs": ["<path relative to the repository root>", "…"]
```

This is additive. Configs without it are valid and behave as before.

## Data & Persistence

None. The format of `evidence/last-run.json` is unchanged. Fingerprints of modules that declare
inputs change value, so open tickets with passing evidence for spec-tooling or oms-knowledge-base
run those modules once more (proposal, Impact).

## Events & Messaging

None. There is no messaging in the spec engine.

## Domain, State & Orchestration

None. Ticket stages and gates are unchanged. The verify gate's freshness check already compares
fingerprints per module and now sees the inputs through them.

## Alternatives & Decisions

- **D1 — Literal paths, no patterns** (the deferred question). Patterns such as
  `tools/*-check/**` save little here: every input in this repository is a file or a whole
  folder. They would also make a typo match nothing silently. `:(literal)` stops git from reading
  `*`, `?` or `[` in a path as a pattern. Rejected: git pathspec globs, which would only need the
  `:(literal)` prefix dropped.
- **D2 — One rule for what a path covers.** Inputs follow the rule of the module's own folders:
  tracked and untracked-but-not-ignored files (proposal, resolved assumption). Rejected: hashing
  every file on disk under the path, which would include `node_modules` and build output.
- **D3 — Inputs go into the module's own file set, not into a separate hash.** The fingerprint of
  a module without inputs is unchanged, so its old evidence is still valid (AC-6). A file listed
  twice counts once. Rejected: a second hash field in `moduleRuns`, which would change the
  evidence format and its readers (the cockpit) for no gain.
- **D4 — Invalid entries fail `spec verify` and are ignored elsewhere.** The verify run is where
  inputs matter and where the error is actionable. A crash in `spec status` or the Stop hook over
  a config typo would be worse. Rejected: failing every command on a bad config.
- **D5 — Which inputs this repository declares.** These are the files the commands read, from the
  reading of `spec.test.mjs` and the two checkers above.
  - The spec-tooling list does not name the siblings (outside the repository) or `oms-ui/frontend`
    as a whole: only `package.json`, `eslint.config.mjs` and `src` (which its lint test lints) are
    read.
  - For oms-knowledge-base, the checker folders are declared. Not declared: the documents across
    the repository that `docs-check --root ..` reads. That would be most of the repository, and
    the knowledge-base module would then go stale with every code change. `--all` stays the answer
    there, and the README says so.
  - Changed during planning: `.github/workflows` and two knowledge base pages are declared
    too, because `ci-workflow.test.mjs` checks those files. The first reading covered only `spec.test.mjs`.
  - Changed after the independent review, which found reads that the lists above missed:
    - spec-tooling also gets `oms-ui/frontend/src`, `.gitignore` and `tools/okf-check/package.json`;
    - oms-knowledge-base also gets `specs/config.json`, `specs/templates`, `.github/workflows`, the
      Avro and OpenAPI contracts, `oms-core/src/main` and `openwiki`, which the checkers' own tests
      read. Its commands take seconds, so the extra re-runs are cheap;
    - what stays undeclared is the scan of documents and source comments across the repository by
      docs-check and check-kb-refs;
    - AC-10's test pins both lists in full.
- **D7 — Files are listed with `ls-files -z`** (added after the review), for folders and inputs:
  without it git quotes a non-ASCII name and the file is skipped. Hashes of ASCII names are the same.
- **D6 — `moduleFolders` stays as it is.** The early hook block uses it, and inputs must not widen
  that block (proposal, out of scope). The new `moduleInputs` is used only by the fingerprint and
  the validation.
- No new dependency and no build change (P-17).

## Risks & Mitigations

- **Inputs make the two modules run more often.** A change to `specs/README.md` re-runs the engine
  suite (about 4 minutes). That is intended: today those runs are silently skipped.
- **A declared input that is renamed later.** The input then matches nothing and silently stops
  counting. Mitigation: AC-10's test pins the paths of this repository's inputs and fails when one
  no longer exists.
- **Performance.** One more `git ls-files` per module with inputs, plus hashing the listed files.
  `.claude/skills` and `specs/templates` are small, so the cost is well under a second.
- **Windows paths in config.** `path.resolve` then `relative` plus `/` normalisation makes
  `specs\\config.json` work as well.

## Test Strategy

All tests are new, in `specs/tools/spec.test.mjs`, in a group `SPEC-0163`. They use the SPEC-0155
helpers:
- `modulesRepo`, with module folders `a`, `b` and `mark.mjs`;
- `verifyRun`, `startedModules`, `clearRuns`, `lastRun`, `setConfig`, `statusOf`.

A shared file `shared/x.txt` outside the module folders serves as the input.

| AC | Level | Test | What it asserts |
|---|---|---|---|
| AC-1 | CLI (temp repo) | `an input change re-runs its module (SPEC-0163 AC-1)` | `a` has `inputs: ['shared/x.txt']`. After a passing run, editing `shared/x.txt` makes the next `verify` start `a`, and `lastRun().moduleRuns.a.reused === false` |
| AC-2 | CLI | `an input change leaves other modules reused (SPEC-0163 AC-2)` | Same setup with `b` and no inputs. After the edit, `startedModules` is `['a']` and `moduleRuns.b.reused === true` |
| AC-3 | CLI | `an input change makes the evidence stale (SPEC-0163 AC-3)` | Ticket at `verify` with passing evidence. After the edit, `gate 1 verify` exits 1 with `evidence is stale for module(s) a`, and `status 1 --json` lists `staleModules: ['a']` |
| AC-4 | CLI | `a folder input counts changes, additions and deletions, not ignored files (SPEC-0163 AC-4)` | `a` has `inputs: ['shared']`. Each of these re-runs `a`, with a passing run between them: editing a committed file, adding an untracked file, deleting a committed file. Adding a file matched by `.gitignore` leaves `a` reused |
| AC-5 | CLI | `unchanged inputs are reused across commits and line endings (SPEC-0163 AC-5)` | After a passing run, `git add -A && git commit` with the input unchanged, then rewriting the input with CRLF line endings: both following runs reuse `a` |
| AC-6 | CLI | `evidence from before inputs is still valid without inputs (SPEC-0163 AC-6)` | Evidence written by the engine as committed before this change (`git show 5174520:specs/tools/spec.mjs`, a pinned commit as in the SPEC-0155 legacy test) for modules without inputs. The new engine reuses both |
| AC-7 | CLI | `a missing input is no error and counts once it appears (SPEC-0163 AC-7)` | `inputs: ['shared/later.txt']`, which does not exist: verify exits 0. After creating the file, the next run starts `a` |
| AC-8 | CLI | `an input outside the repository or not a string fails before any command (SPEC-0163 AC-8)` | For `['../elsewhere']`, `[42]` and `'shared'` (not a list): exit ≠ 0; stderr names module `a` and the entry; `tmp/runs.log` has no start marker |
| AC-9 | CLI | `ticket folders stay outside an input (SPEC-0163 AC-9)` | `inputs: ['specs']`. After a passing run, editing the ticket's `proposal.md` and a run's evidence leaves `a` reused and not stale. A new file under `specs/` outside the ticket folders re-runs `a`, which shows the input itself is counted |
| AC-10 | CLI on this repository | `this repository declares the inputs of spec-tooling and oms-knowledge-base (SPEC-0163 AC-10)` | Reads oms's `specs/config.json`: spec-tooling's inputs include `specs/config.json`; oms-knowledge-base's include `tools/okf-check` and `tools/docs-check`; every declared input exists. The mechanism that turns a declared input into a re-run is AC-1's |
| AC-11 | CLI on the siblings | `developer-cockpit and knowledge-server have the inputs-aware engine (SPEC-0163 AC-11)` | `install <repo> --check` exits 0 for each sibling present, and its `spec.mjs` contains `moduleInputs`. Skipped when a sibling is not checked out |

The SPEC-0155 tests, which share the fingerprint, must stay green unchanged.

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No API or schema contract touched |
| P-02 | Specification before code, generated models only | n/a | No generated models; the config key is specified here |
| P-03 | Never edit generated code | n/a | No generated code |
| P-04 | Contracts evolve compatibly | comply | `inputs` is optional and additive; the evidence format is unchanged; modules without inputs hash as before (AC-6) |
| P-05 | Every state change is recorded in the event log | n/a | No order state |
| P-06 | Kafka only through the transactional outbox | n/a | No Kafka |
| P-07 | Schema changes through new Liquibase changesets | n/a | No database |
| P-08 | Concurrency and idempotency are explicit | comply | Fingerprints stay content hashes, so a re-run with unchanged inputs is reused (AC-5) |
| P-09 | Commands and queries stay separate | n/a | No CQRS code |
| P-10 | State transitions go through the state machine and task pipeline | n/a | Ticket stages unchanged |
| P-11 | Layering and conventions | comply | Two helpers next to `moduleFolders`; config read like `cwd` and `lock`; errors through `fail()` |
| P-12 | Jackson 3 only | n/a | No Java |
| P-13 | Errors and validation follow the framework specs | n/a | CLI errors through `fail()`, as elsewhere in the engine |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | One test per AC, written before the code |
| P-15 | Observability | n/a | No service |
| P-16 | Security | comply | Inputs outside the repository are refused (AC-8); paths are passed to git as `:(literal)` arguments, not through a shell |
| P-17 | Simplicity and dependencies | comply | No dependency; one config key and two small helpers |
| P-18 | Modules build standalone | comply | The siblings get the same engine through `spec install`; the key is optional |
| P-19 | Documentation follows behaviour | comply | `specs/README.md` describes `inputs` in this ticket |

## Knowledge Base Updates

None in `oms-knowledge-base`: no page describes how verify evidence is fingerprinted. The
`specs/README.md` changes are listed under Approach.
