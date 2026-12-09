# Spec-Driven Development

A lightweight, dependency-free workflow, modelled on OpenSpec, for taking a change from intent to
verified result. It is built from Markdown documents, one Node script (`specs/tools/spec.mjs`, no
npm packages), Claude Code skills and two hooks.

What is specific to this repository lives in two files: `specs/config.json` (project name, ticket id
prefix, modules and their verify commands, hook rules) and `specs/project.md` (what to read, the
closest examples, code generation and test conventions). The same engine runs in oms,
developer-cockpit and knowledge-server; see [Tickets in several repositories](#tickets-in-several-repositories).

```
 ticket (goal)
     │
     ▼
 ┌──────────┐ gate ┌──────────┐ gate ┌──────────┐ gate ┌───────────┐ gate ┌──────────┐ gate
 │ proposal │─────▶│  design  │─────▶│   plan   │─────▶│ implement │─────▶│  verify  │─────▶ done ─▶ archive
 └──────────┘  ▲   └──────────┘      └──────────┘      └───────────┘      └──────────┘
   why & what  │    how + policy      ordered,          test-first,        evidence: tests,
   + ACs       │    compliance        traceable tasks   tick on verify     policies, review,
               │                                                           verdict
        human approval (default)
```

## Layout

```
specs/
├── README.md                     this file
├── config.json                   project, idPrefix, approvals, autopilot limits, git behaviour,
│                                 per-module verify commands, hook rules (hooks.deny)
├── project.md                    this repository's guide for the skills and the reviewer
├── policies/
│   ├── architecture-policies.md  P-01…P-NN, the rules every design and verification is judged by
│   └── rules.json                machine-checkable rules behind those policies
├── templates/                    ticket, proposal, design, tasks, verification
├── tools/spec.mjs                CLI, gates and hooks
├── changes/<PREFIX>-NNNN-slug/   active tickets (oms: SPEC-, developer-cockpit: DC-, knowledge-server: KS-)
└── archive/<PREFIX>-NNNN-slug/   finished tickets (the decision record)

.claude/skills/spec-*/SKILL.md    the agent's playbook for each stage
.claude/agents/spec-reviewer.md   independent read-only reviewer used at verify
.claude/settings.json             hook registration
.github/workflows/spec-gates.yml  the same checks on every pull request
```

## Quick start

In Claude Code:

| Command | What happens |
|---|---|
| `/spec-new <what you want>` | creates `specs/changes/SPEC-NNNN-…/` with your goal in `ticket.md` |
| `/spec-run SPEC-NNNN` | autopilot: drafts the proposal, stops for your approval, then designs, plans, implements and verifies to done |
| `/spec-propose`, `/spec-design`, `/spec-plan`, `/spec-implement`, `/spec-verify` | run one stage at a time, reviewing as you go |
| `/spec-archive SPEC-NNNN` | close out, update the knowledge base, draft the PR text |

From any terminal:

```bash
node specs/tools/spec.mjs list
node specs/tools/spec.mjs status SPEC-0003
node specs/tools/spec.mjs approve SPEC-0003        # humans only, the hook blocks agents
node specs/tools/spec.mjs withdraw SPEC-0028 "Superseded by SPEC-0039"   # humans only
node specs/tools/spec.mjs check --all              # audit the whole repo against rules.json
```

`node specs/tools/spec.mjs help` lists every command.

`list`, `status` and `gate` also take `--json` (put it last) for tools that read the workflow. The
text output and exit codes stay the same:

```bash
node specs/tools/spec.mjs list --all --json        # { user, types, tickets: [...], errors: [{ dir, error }] }
node specs/tools/spec.mjs status SPEC-0003 --json  # ticket + goal, log, taskList, gate, evidence { fresh }, next
node specs/tools/spec.mjs gate SPEC-0003 --json    # { stage, pass, errors, warnings, exceptions }
```

`gate` also takes `--draft <file>` (one of `proposal.md`, `design.md`, `tasks.md`,
`verification.md`): it gates as if that document contained the text read from stdin, and writes
nothing. Editors use it to show gate results while you type:

```bash
cat my-draft.md | node specs/tools/spec.mjs gate SPEC-0003 proposal --draft proposal.md --json
```

### In the Developer Cockpit

The [developer cockpit](https://github.com/tbaderts/developer-cockpit), a separate repository, has a **Spec Tickets** view and a spec-workflow overview on its
Dashboard. They show your tickets (owner = `git config user.name`), stage, gate result, task and AC
progress, evidence freshness and the documents, and refresh live when files under `specs/` change.
The current stage's document can be edited there, with the gate re-checked as you type
(`gate --draft`), and tasks can be ticked at the implement stage; `ticket.md` stays CLI-only.
Its buttons run the same CLI commands (new, advance, reopen, block/unblock, withdraw, note,
autopilot, approve), so every rule above applies unchanged. **Approve** there is a human action: it asks for
confirmation, is only offered while a stage is awaiting approval, and records the git user as
approver. The cockpit's WebSocket and AI features cannot trigger it. See `spec/03-features.md` §1
in the cockpit's repository.

## The documents

| File | Stage | Owner | Gate checks |
|---|---|---|---|
| `ticket.md` | — | requester + CLI | Goal is stated. Frontmatter holds status, modules, approvals; the body ends with an audit log |
| `proposal.md` | 1 | agent | all sections filled; ≥1 `**AC-n**`; no `[open]` questions; modules set |
| `design.md` | 2 | agent | all sections; every AC in Test Strategy; every policy ruled `comply`/`n/a`/`exception` with justification |
| `tasks.md` | 3 | agent | every task has `verify:`; every AC covered by a task |
| *(implementation)* | — | agent | all tasks ticked; policy check on the diff passes |
| `verification.md` | 4 | agent + reviewer | every AC PASS with evidence; every policy reviewed; fresh `evidence/last-run.json` that passed; `Verdict: GOAL MET` |

All gates also fail while any `<!-- FILL … -->` marker remains.

## How "done" is established

Most automated workflows stop at "the agent says it's done". This one requires four independent
pieces of evidence before `done`:

1. **Machine evidence.** `spec verify` runs the policy rules and every affected module's build and
   tests, including the consumers of a changed contract (`impacts` in `config.json`). The result
   is stored with a content fingerprint of those modules. Any later code change makes it stale and
   the gate refuses it.
2. **Traceability.** Each AC traces from proposal → design Test Strategy → task → passing test,
   and the agent must cite the test that proves it.
3. **Independent review.** The `spec-reviewer` agent, with fresh context, a read-only toolset and
   a brief to find reasons it is not done, judges goal, ACs and policies.
4. **Goal assessment.** The result is compared with the requester's original words in `ticket.md`,
   not only with the ACs the agent wrote.

## Withdrawing a ticket

A ticket that will not be implemented (superseded by another, merged, or dropped) is closed with
`spec withdraw <id> "<reason>"`, at any stage before `done` (SPEC-0040). The ticket gets status
`withdrawn`, keeps the stage it was at (`withdrawn_from`) and the reason (`withdrawn_reason`,
also in its log), loses autopilot and any pending approval, and moves to `specs/archive` at once.
It then takes no part in gates, `spec ci` or the hooks; `spec list --all` and `spec status` still
show it. A `done` ticket is archived instead. Withdrawing is the requester's decision, like
approving: the PreToolUse hook blocks it for agents, which block a ticket they think is obsolete
and say why. There is no un-withdraw command; move the folder back and edit `ticket.md` by hand.

## Human gates and autonomy

You choose how much autonomy to give in `specs/config.json`:

- `approvals.<stage>: true` means the ticket stops after that stage's gate passes until a human runs
  `spec approve`. The default asks only for **proposal** approval, the one place where a human
  confirms *what* is being built. Everything after that is checked by evidence. Set
  `"verify": true` as well if you want to sign off on every result.
- A design that declares a policy `exception` **always** requires approval, whatever the config says.
- `autopilot.maxIdleStops`: how often the Stop hook may push a stalled agent before it gives up and
  switches autopilot off.
- `autopilot.maxGateAttempts` / `maxVerifyAttempts`: when the agent should block instead of
  retrying.
- `git.branchPerTicket`: create a `spec/<id>-…` branch when implementation starts. It is off,
  because the repository works directly on `main` (see Git Workflow in CLAUDE.md). Turn it on only
  together with a branching workflow that pushes and merges those branches.
- `git.commitPerTask`: commit after each task. It is off, because CLAUDE.md asks for human review
  before committing.

## Hooks (`.claude/settings.json`)

| Hook | Always | Only while a ticket is on autopilot |
|---|---|---|
| PreToolUse | blocks the edits `config.json` → `hooks.deny` lists (in oms: `build/generated*` (P-03), stray `src/main/{openapi,avro}` outside oms-contracts (P-01)); blocks edits to `ticket.md` and `evidence/`; blocks `spec approve` and `spec withdraw` from the agent | blocks the `early` rules of `hooks.deny` before the plan gate passes, only inside that ticket's module folders (its name and `cwd`), or everywhere while it has no modules (in oms: code in the ticket's `oms-*` modules; SPEC-0112); blocks edits to policies, templates, tools and config |
| Stop | — | refuses to let the agent stop before the ticket is done, awaiting approval or blocked |

The hooks are guardrails against an agent drifting, not a security boundary. A determined shell
command can still change files.

The hooks are registered in the committed `.claude/settings.json` (SPEC-0081), so every clone and
session gets them. Claude Code reads hook settings when a session starts, so a session that was
already running may need a review in `/hooks` or a restart. `specs/tools/settings-hooks.json` is the
reference copy of that registration. It also allows `node specs/tools/spec.mjs` without permission
prompts. Keep the two files in step (`spec install` merges the hooks into another repository's settings).
In oms, `node --test tools/spec-hooks/check-hooks.test.mjs` fails if they differ. It also runs the registered commands through Git Bash to check that they deny and allow
as described above.

## Policies

`policies/architecture-policies.md` is the single list of architecture rules. Designs rule on each
policy and verifications review each one. Policies with a mechanical check have a rule in
`rules.json`:

| Rule type | Meaning |
|---|---|
| `forbid-path` | no file matching `paths` may exist in the change |
| `forbid-pattern` | no **added line** in matching files may match `pattern` |
| `immutable` | matching files may not be modified, deleted or renamed (e.g. applied changelogs) |
| `warn-on-change` | flag changes to matching files for review |
| `require-change` | if `paths` change in a module, something matching `then` must change too (`{module}` placeholder) |

`spec check` looks only at the change since the base branch, so existing debt does not block a
ticket. `spec check --all` audits the whole repository. In oms it currently reports the Jackson 2
`ObjectMapper` in `JsonHelper` and `ddl-auto: create-drop` in `application-dev.yml`.

## Extending

- **New policy:** add a `### P-NN — Title` section to `architecture-policies.md`, plus a rule in
  `rules.json` if it can be automated. New tickets get the row automatically.
- **New module:** add it to `config.json` → `modules` with its `verify` commands (and `cwd` if the
  build does not run from the module root).
- **New hook rule:** add `{ "pattern", "unless"?, "early"?, "message" }` to `config.json` →
  `hooks.deny`. `pattern` and `unless` are regular expressions on the repository-relative path;
  `early` rules apply only while an autopilot ticket is before its plan gate, and only to paths inside
  that ticket's module folders (or everywhere while it has no modules); the message may use
  `{path}`, `{ticket}` and `{stage}`.

## Tickets in several repositories

Each repository owns its tickets (SPEC-0086). A change is ticketed, committed and checked where
its code lives:

| Repository | Ticket ids | Modules |
|---|---|---|
| oms | `SPEC-nnnn` | the oms-* modules, `spec-tooling` (this CLI) |
| developer-cockpit | `DC-nnnn` | `developer-cockpit` |
| knowledge-server | `KS-nnnn` | `kb-server`, `kb-explorer` |

- **One engine, installed.** The engine is `specs/tools/spec.mjs`, the templates, the `spec-*`
  skills, the reviewer agent and the hook block. Its source is here in oms. Install or refresh it in
  a sibling checkout:
  ```bash
  node specs/tools/spec.mjs install ../developer-cockpit --prefix DC --project "Developer Cockpit"
  node specs/tools/spec.mjs install ../developer-cockpit --check   # exit 1 lists files that drifted
  ```
  `install` overwrites the engine files. It writes `specs/config.json`, the policies,
  `specs/project.md` and this README only when they are missing, and merges the spec hooks into
  `.claude/settings.json` without touching other keys. After changing the engine in oms, re-run it
  for each repository, so that `install <repo> --check` passes.
- **Per repository:**
  - `specs/config.json` → `idPrefix`, `project`, `modules`, `hooks.deny`;
  - its own `policies/architecture-policies.md` (numbered `P-01…` in each repository);
  - `specs/project.md`, which the skills read instead of any built-in project knowledge;
  - a `cockpit.yaml`, so the Developer Cockpit can open it.
- **Gates see their own repository.** `spec check` and the evidence fingerprint use the git diff of
  the repository the ticket lives in.
- **In the Developer Cockpit,** the workspace selector in the status bar switches between the
  repositories (each shown with its GitHub `owner/name`). The Spec Tickets view then shows that
  repository's tickets.
- Tickets SPEC-0002 … SPEC-0085 about the cockpit stay in the oms archive as history. New cockpit
  work is ticketed in developer-cockpit.
