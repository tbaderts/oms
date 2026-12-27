# Proposal — SPEC-0121: Run the KB checks in spec verify (TD-14)

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

TD-14 in the [technical-debt register](../../../oms-knowledge-base/architecture/technical-debt/technical-debt-register.md):
`specs/config.json` gives `oms-knowledge-base` the module setting `"verify": []`. A ticket whose
modules include the knowledge base therefore passes `spec verify` without one knowledge-base check.
CI does run `okf-check` and docs-check, but only after commit and push. In between, a ticket can be
reviewed and closed with a broken link, a page without frontmatter, or a reference to a deleted
page. `delivery/ci-cd.md` tells people to run the checks by hand.

Since SPEC-0117 there is a fifth check: `tools/docs-check`, which covers the READMEs, the SVGs,
retired terms and, since SPEC-0118, port clashes. It is not in any `verify` list either.

Separately, `specs/templates/design.md` gives `oms-core/src/main/java/.../OrderAcceptCommandProcessor.java`
as its example of a file reference. That class no longer exists (the lifecycle processors replaced
it), so every new design starts with a dead example.

Both files are gate configuration, and the hook denies agents edits to them. This ticket prepares
the change as a patch, a human applies it, and the ticket then verifies it.

## What Changes

- The `oms-knowledge-base` module's `verify` in `specs/config.json` runs, from its folder:
  1. `node ../tools/okf-check/okf-check.mjs .`;
  2. `npm --prefix ../tools/okf-check test`;
  3. `node ../tools/okf-check/check-kb-refs.mjs ..`;
  4. `node ../tools/docs-check/docs-check.mjs --root ..`;
  5. `npm --prefix ../tools/docs-check test`.

  Together they take about 40 s today.
- `spec verify` for a ticket that touches the knowledge base fails when any of these fails.
- `specs/templates/design.md`'s example file reference names a class that exists.
- A new spec-tooling test pins both: the five commands, and an existing class in the template.
- TD-14 is resolved in the register, and `delivery/ci-cd.md` no longer says to run the checks by
  hand.

## Scope

### In scope

- A patch for `specs/config.json` and `specs/templates/design.md` in the ticket folder, applied by a
  human with `git apply`.
- `tools/docs-check/test/kb-gate.test.mjs`.
- The register and `delivery/ci-cd.md`, plus a `log.md` entry.

### Out of scope

- Changing CI, which already runs `okf-check` and docs-check.
- Changing what the checks check.
- Installing the tools' npm dependencies inside `verify`. CI runs `npm ci`, and locally the
  dependencies are installed once. The new test names the command to run when they are missing.
- Making the drift warnings fail verify. They stay warnings.

## Acceptance Criteria

<!-- One criterion per bullet, numbered AC-1, AC-2, …, in the form
       - **AC-n** — Given <context>, when <action>, then <observable outcome>.
     Rules:
       * Objectively testable by an automated test, with no judgement needed.
       * Observable from outside the unit (API response, persisted state, event in order_events,
         message on a topic, metric, log line), not "the code uses X".
       * Cover the unhappy paths: invalid input, illegal state transition, duplicate delivery,
         concurrency conflict, where relevant.
       * Include non-functional criteria (latency, throughput, observability) when the change
         affects them, with a number and how it is measured. -->

- **AC-1** — Given `specs/config.json`, when the `oms-knowledge-base` module's `verify` is read,
  then it lists `okf-check` on the knowledge base, the okf-check tests, `check-kb-refs`, docs-check
  and the docs-check tests. `kb-gate.test.mjs` asserts it.
- **AC-2** — Given the current repository, when each of those commands runs in the module's folder,
  as `spec verify` runs it, then each exits 0.
- **AC-3** — Given a knowledge base with an error (a test copy with a broken internal link), when
  the configured `okf-check` command runs against it, then it exits non-zero. A broken knowledge
  base cannot pass the gate.
- **AC-4** — Given `specs/templates/design.md`, when its example file references under
  `oms-core/src/main/java/` are read, then each names a class that exists in oms-core, and
  `OrderAcceptCommandProcessor` appears nowhere in `specs/templates/`.
- **AC-5** — Given this ticket's own `spec verify`, when it runs, then its evidence shows the
  `oms-knowledge-base` commands ran and passed. TD-14 is listed as resolved, and
  `delivery/ci-cd.md` names the commands `spec verify` runs instead of saying "none configured".

## Impact

| Area | Impact |
|---|---|
| Modules | oms-knowledge-base, spec-tooling (`specs/config.json` and `specs/templates/design.md`, applied by a human) |
| Contracts (OpenAPI / Avro) | none |
| Data (tables, migrations) | none |
| Events / Kafka topics | none |
| Consumers (oms-ui, downstream) | Every ticket that touches the knowledge base: its `spec verify` runs about 40 s longer, and fails on a broken knowledge base |
| Knowledge base | `architecture/technical-debt/technical-debt-register.md`, `delivery/ci-cd.md`, `log.md` |

## Open Questions

- [resolved] How does a gate-config change get made when agents cannot edit it? → As the goal
  says: the ticket writes `gate-config.patch` in its folder and blocks at implement with the
  `git apply` command. Verify runs after a human applies it.
- [resolved] Which class should the template name? → assumption:
  `oms-core/src/main/java/org/example/oms/service/lifecycle/OrderLifecycleCommandProcessor.java`,
  which exists and handles the accept and reject the old example meant.
- [resolved] Should docs-check be under `oms-knowledge-base`, or a module of its own? → assumption:
  under `oms-knowledge-base`, as the goal says. docs-check is not a spec module, and the knowledge
  base is the module every documentation ticket names.
