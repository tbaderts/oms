# Design — SPEC-0084: Show Docker image build age and freshness

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

All code is in the sibling repository `../developer-cockpit` (Electron + React + TypeScript,
vitest). Paths below are relative to it.

- `src/main/services/DockerService.ts` (SPEC-0043). `listContainers()` runs `docker ps -a --format
  json` and `docker stats --no-stream --format json` through an injected `execFile` (10 s timeout),
  and merges them into `DockerContainer` rows. Every method returns a typed result (`DockerStats`)
  rather than throwing. `runCli` logs failures with `console.warn('[docker] …')`.
- `src/main/ipc/docker.ipc.ts` creates `new DockerService(deps.execFile ?? cp.execFile)` and
  handles `docker:list` / `docker:logs`. `deps.execFile` is the test seam.
- `src/shared/types/docker.ts` holds `DockerContainer`, `DockerStats` and `DockerLogs`.
- `src/renderer/stores/docker.ts` (zustand) holds `load()`, called every
  `dockerRefreshIntervalSeconds` (default 5) from `DockerView`. `src/renderer/views/docker/DockerView.tsx`
  renders the table: Status, Name, Image, Health, CPU, Memory, Ports, Uptime.
- Tests: `test/main/DockerService.test.ts` (fake `execFile` dispatching on `args[0]`),
  `test/main/docker.ipc.test.ts`, `test/renderer/DockerView.test.tsx` (mocked `window.cockpit.docker`).
- What Docker exposes, checked against the running OMS stack:
  - `docker inspect <container>`: `.Image` (sha256 id), `.Config.Image` (`oms-core:latest`), and the
    labels `com.docker.compose.project`, `.project.working_dir` (`C:\data\workspace\oms`),
    `.project.config_files` and `.service` (`oms-core`).
  - `docker image inspect`: `.Id`, `.Created` (RFC 3339), `.RepoTags`.
  - `docker compose config --format json`: `services.<svc>.build.context` (absolute path). In the
    OMS stack it is set for oms-core, streaming-service, exchange-simulator, oms-ui and
    price-service, and absent for postgres, grafana and the others.
- **Closest example:** `DockerService` itself, with its injected `execFile`, typed results,
  non-fatal stats step and JSONL parsing. The new code follows it.
- Read: proposal.md, the SPEC-0043 code and tests above, and `oms-knowledge-base/tools/developer-cockpit.md`.

## Approach

### Shared type (`src/shared/types/docker.ts`)

These fields are added to `DockerContainer`. All are optional, which keeps the change additive.

```ts
/** When the container's image was built (RFC 3339 from `docker image inspect .Created`). Absent if unknown. */
imageCreated?: string;
/** True when the container's tag now resolves to a different (newer) image than the one it runs (SPEC-0084). */
newerImage?: boolean;
/** Set when the compose build context changed after the image was built (SPEC-0084). */
sourceChange?: DockerSourceChange;

export interface DockerSourceChange {
  /** `commit`: a commit touched the context; `uncommitted`: a modified working-tree file did. */
  kind: 'commit' | 'uncommitted';
  /** When the newest change happened (RFC 3339). */
  at: string;
  /** Short hash and subject, for `commit`. */
  commit?: string;
  subject?: string;
}
```

### New `src/main/services/DockerFreshness.ts`

This class keeps `DockerService` small. It is constructed with the same `execFile`, the docker path,
a `gitPath` (`'git'`), `now: () => number` (default `Date.now`) and
`mtime: (file) => Promise<number | undefined>` (default `fs.promises.stat(...).mtimeMs`, `undefined`
on error). It exposes `annotate(containers): Promise<DockerContainer[]>`:

1. **Container details.** `docker inspect <id…>` (one call, JSON array) gives each container's
   `Image` id, `Config.Image` reference and compose labels.
2. **Images.** `docker image inspect <unique image ids…> <unique tag refs…>` (one call) is turned
   into a map `id → {created, repoTags}`.
   - A missing ref makes the CLI exit non-zero but still print the found images. So stdout is parsed
     even when `err` is set, and a missing ref is simply absent.
   - `imageCreated` is `map[container.ImageId].created`.
   - The **tag's current id** is the id of the image whose `RepoTags` contains the normalised ref.
     Normalising adds `:latest` when there is no tag. References that are digests (`@sha256:`) or
     bare ids are skipped.
   - `newerImage = tagId !== undefined && tagId !== containerImageId`.
3. **Source changes, per compose project.** This step is cached for 60 s, keyed by project name plus
   working dir, using `now()` (AC-8).
   - **Build contexts:** `docker compose -p <project> --project-directory <working_dir> -f <each config file> config --format json`,
     with `cwd: working_dir`. The result is a map `service → build.context` for the services that
     have `build`.
   - **For each build context:**
     - Latest commit: `git -C <context> log -1 --format=%ct%x09%h%x09%s -- .`. That gives a time in
       seconds, the short hash and the subject.
     - Uncommitted files: `git -C <context> status --porcelain=v1 -z --untracked-files=all -- .`.
       The paths it prints are relative to the repository top, so they are resolved with
       `git -C <context> rev-parse --show-toplevel`. `mtime()` is taken for each file, and the
       newest wins. Deleted files (no mtime) are skipped.
   - **The cache** stores, per service: `{ commitAt, commit, subject, uncommittedAt }`.
   - **For a container of that project and service,** with `created = imageCreated`:
     - If `commitAt > created`, set `sourceChange = { kind: 'commit', at, commit, subject }`.
     - Else, if `uncommittedAt > created`, set `sourceChange = { kind: 'uncommitted', at }`.
     - Otherwise there is no source change.
   - Containers without compose labels, or whose service has no `build`, get no source check and
     run no git command (AC-5).
4. **Failures are contained.** Each step catches its own failure, so a failure leaves only that
   step's fields unset (AC-7). A failed source check is cached like a successful one, so a broken
   project is not retried every 5 s. Failures are logged once per step with
   `console.warn('[docker] freshness …')`, as `runCli` already does.

### `DockerService.listContainers()`

After building `containers`, it calls `await this.freshness.annotate(containers)` inside
`try/catch`. If that throws, the plain rows are returned. The constructor creates a
`DockerFreshness(execFile, dockerPath)` by default, or takes one as an optional third parameter so
tests can inject a clock or mtime. `docker.ipc.ts` needs no change, because the service owns its
freshness instance, so the 60 s cache lives as long as the IPC registration.

### Renderer

- A new `src/renderer/lib/imageAge.ts` provides `formatImageAge(createdIso, now = Date.now())`:
  - under 1 h: "built N min ago";
  - under 48 h: "built N h ago";
  - otherwise: "built N d ago";
  - an invalid date gives `''`.
- **`DockerView` Image cell:** the image name, then on a second line in small muted text the age,
  with `title` = the ISO timestamp shown as UTC (`YYYY-MM-DD HH:mm UTC`). After that come the
  badges:
  - "newer image" (amber, `data-testid="docker-newer-image-<name>"`, title "The tag now points to a
    newer image; recreate the container");
  - "source changed" (amber, `data-testid="docker-source-changed-<name>"`). Its title is
    "Commit <hash> <subject> at <time>, after the image was built; rebuild the image" or
    "Uncommitted changes at <time>, after the image was built; rebuild the image".
- **Summary line:** above the table, when `outdated = containers.filter(c => c.newerImage || c.sourceChange).length > 0`,
  show `<p data-testid="docker-outdated-summary">{outdated} of {containers.length} containers run an outdated image</p>`.
- The store doesn't change, since it already stores what `list()` returns.

```mermaid
sequenceDiagram
  participant V as DockerView (every 5 s)
  participant S as DockerService.listContainers
  participant F as DockerFreshness.annotate
  participant D as docker CLI
  participant G as git
  V->>S: docker:list
  S->>D: ps -a, stats --no-stream
  S->>F: annotate(rows)
  F->>D: inspect <ids>, image inspect <ids, refs>
  alt project cache older than 60 s
    F->>D: compose -p … config --format json
    F->>G: log -1 / status --porcelain / rev-parse (per build context)
  end
  F-->>V: rows + imageCreated, newerImage, sourceChange
```

| What Changes bullet | Where |
|---|---|
| Image build time | `DockerFreshness` step 2 → `imageCreated`; `formatImageAge` + Image cell `title` |
| Newer image available | step 2 → `newerImage`; "newer image" badge |
| Source changed since build | step 3 → `sourceChange`; "source changed" badge and title |
| Summary line | `DockerView` summary `<p>` |
| Partial results instead of failure | per-step catch in `annotate`; `listContainers` try/catch |
| Project-neutral | only Docker labels, compose config and git are read; no project names in code (the `noProjectSpecifics` test guards this) |

## Contract Changes

None to OMS contracts (no OpenAPI or Avro). The cockpit's internal IPC result `DockerContainer`
gains three optional fields (`imageCreated`, `newerImage`, `sourceChange`). This is additive, and
existing fields and channels are unchanged.

## Data & Persistence

None. The only state is an in-memory 60 s cache in `DockerFreshness`, with no persistence.

## Events & Messaging

None. Nothing touches `order_events`, the outbox or Kafka.

## Domain, State & Orchestration

None. This is a read-only desktop tool view, with no order state, state machine or validation.

## Alternatives & Decisions

- **Decision: run git through the injected `execFile`, not the existing `GitService` (simple-git).**
  `GitService` is bound to the workspace root. Compose build contexts may live in any repository,
  for example kb-server's compose in `../knowledge-server`. Using the same `execFile` also keeps one
  test seam, as the existing Docker tests use. Rejected: a second simple-git instance per context,
  which is harder to fake and adds a code path.
- **Decision: put freshness in its own `DockerFreshness` class.** Rejected: growing
  `listContainers()`. Its tests (the CLI-shaped fakes) would get much larger, and the 60 s cache and
  clock need their own seam.
- **Decision: find build contexts with `docker compose config`, not by parsing the YAML ourselves.**
  The compose CLI resolves `extends`, profiles, env interpolation and relative paths. Rejected:
  reading the compose file with a YAML library, which would get those cases wrong.
- **Decision: get the tag's current image from the same `image inspect` call.** Rejected:
  `docker images --format json`, an extra call that lists every image. The `RepoTags` match is
  enough.
- **Decision: cache the source check for 60 s per compose project, and inspect images on every
  refresh.** Image inspection is two fast local calls and shows a rebuild within one refresh. Git
  and compose are slower, and the 60 s cache keeps them off the 5 s loop (AC-8).
- **Dependencies:** none added. Only `child_process.execFile` and `fs.promises` are used.

## Risks & Mitigations

- **More CLI calls per refresh** (two more docker calls every 5 s, and compose plus git every 60 s
  per project). They are bounded by the existing 10 s timeout. Freshness runs after the base rows,
  and a slow or failing step only leaves fields unset. AC-8 covers the cache.
- **`image inspect` with a missing tag exits non-zero.** stdout is parsed even when the call fails.
  A unit test covers a missing ref.
- **Clock skew between image `Created` (daemon clock) and commit time.** With Docker Desktop on the
  same machine, the skew is negligible. Commit time is the committer time (`%ct`).
- **Files the Dockerfile copies from outside the context** (for example shared `oms-contracts`)
  are not seen. This is out of scope per the proposal, and the README documents it.
- **Huge uncommitted trees** (many untracked files) mean many `stat` calls once per 60 s. That is
  acceptable, because `git status` already returns only changed files, and `.gitignore`d files are
  excluded.
- **Command injection:** label and config values are passed as `execFile` arguments with no shell,
  so they can't be interpreted as commands.

## Test Strategy

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | unit (main) | `test/main/DockerFreshness.test.ts` › "sets imageCreated from the container's image (SPEC-0084 AC-1)" | `imageCreated` equals the `Created` of the container's image id. |
| AC-1 | unit (renderer) | `test/renderer/DockerView.test.tsx` › "SPEC-0084 AC-1: shows the image build age with the exact time on hover" | The Image cell has "built 2 d ago", and `title` contains the UTC timestamp. |
| AC-1 | unit (renderer) | `test/renderer/imageAge.test.ts` › "formats minutes, hours and days" | Boundary formatting; an invalid date gives `''`. |
| AC-2 | unit (main) | `test/main/DockerFreshness.test.ts` › "flags a newer image when the tag resolves to another id (SPEC-0084 AC-2)" | Different ids give `newerImage: true`; equal ids give `false`; a missing ref gives `false`, and the non-zero exit with partial stdout is parsed. |
| AC-2 | unit (renderer) | `test/renderer/DockerView.test.tsx` › "SPEC-0084 AC-2/AC-3: shows newer image and source changed badges" | The newer-image badge shows only on the flagged row. |
| AC-3 | unit (main) | `test/main/DockerFreshness.test.ts` › "flags source changed when a commit in the build context is newer (SPEC-0084 AC-3)" | `sourceChange = {kind:'commit', commit, subject, at}`; git ran with `-C <context>`. |
| AC-3 | unit (renderer) | `test/renderer/DockerView.test.tsx` › "SPEC-0084 AC-2/AC-3: shows newer image and source changed badges" | The source-changed badge `title` has the hash and subject. |
| AC-4 | unit (main) | `test/main/DockerFreshness.test.ts` › "flags uncommitted changes newer than the image, and nothing when all is older (SPEC-0084 AC-4)" | An uncommitted file with a newer mtime gives `kind:'uncommitted'`. Everything older gives no `sourceChange`. |
| AC-5 | unit (main) | `test/main/DockerFreshness.test.ts` › "skips the source check for images compose does not build (SPEC-0084 AC-5)" | Postgres-like (no `build`) and non-compose containers get `imageCreated` but no `sourceChange`, and no `git` call for them. |
| AC-6 | unit (renderer) | `test/renderer/DockerView.test.tsx` › "SPEC-0084 AC-6: summarises outdated containers" | "2 of 3 containers run an outdated image" (one container has both badges, counted once). No summary when none are outdated. |
| AC-7 | unit (main) | `test/main/DockerFreshness.test.ts` › "a failing lookup leaves only its fields empty (SPEC-0084 AC-7)" | `image inspect` fails: no `imageCreated`/`newerImage`. Compose or git fails: no `sourceChange`. Rows are otherwise intact. |
| AC-7 | unit (main) | `test/main/DockerService.test.ts` › "SPEC-0084 AC-7: listContainers still returns ok when freshness throws" | `ok: true` with the base fields. |
| AC-8 | unit (main) | `test/main/DockerFreshness.test.ts` › "runs compose and git at most once per project per 60 s (SPEC-0084 AC-8)" | Calls at t=0, 5 s and 59 s give one compose config call. At 61 s a second one runs. `image inspect` runs each time. |

The fakes extend the existing CLI-shaped `execFile` fake. They dispatch on `cmd` (`docker`/`git`)
and on `args`. The module's verify (`npm run typecheck`, `npm test` in `../developer-cockpit`) runs
them all.

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No OpenAPI/Avro. Only the cockpit's internal IPC type changes. |
| P-02 | Specification before code, generated models only | n/a | No contract-generated models. `DockerContainer` is the cockpit's own shared IPC type. |
| P-03 | Never edit generated code | comply | No generated files are touched. |
| P-04 | Contracts evolve compatibly | comply | `DockerContainer` gains only optional fields. `docker:list`/`docker:logs` are unchanged otherwise. |
| P-05 | Every state change is recorded in the event log | n/a | No order state. Read-only inspection. |
| P-06 | Kafka only through the transactional outbox | n/a | No Kafka. |
| P-07 | Schema changes through new Liquibase changesets | n/a | No database. |
| P-08 | Concurrency and idempotency are explicit | n/a | No persistence or message consumption. Overlapping refreshes only read. |
| P-09 | Commands and queries stay separate | n/a | No OMS APIs. |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No order state. |
| P-11 | Layering and conventions | comply | Main-process service with an injected `execFile`, typed results and no throwing, as in `DockerService`. The renderer helper goes in `src/renderer/lib`. |
| P-12 | Jackson 3 only | n/a | No Java. |
| P-13 | Errors and validation follow the framework specs | comply | No API errors. Each freshness step degrades to unset fields and logs a warning, so nothing is swallowed silently. `docker:list` keeps its `ok/code/message` shape. |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Every AC maps to vitest tests above, written before the code. |
| P-15 | Observability | comply | Failures are logged with `console.warn('[docker] freshness …')`, the logging the cockpit's main process already uses (`runCli`). There is no SLF4J or orderId, because this is not an OMS service. |
| P-16 | Security | comply | No secrets. Label and compose values are passed as `execFile` arguments with no shell. Commands only read (`inspect`, `config`, `log`, `status`, `rev-parse`). |
| P-17 | Simplicity and dependencies | comply | One new class, one helper, and additive fields. No new dependencies. Alternatives are recorded above. |
| P-18 | Modules build standalone | comply | Only developer-cockpit code changes. `spec verify` runs its typecheck and tests. |
| P-19 | Documentation follows behaviour | comply | Cockpit README (Docker view) and `oms-knowledge-base/tools/developer-cockpit.md`. |

## Knowledge Base Updates

- `oms-knowledge-base/tools/developer-cockpit.md`: the Docker view shows each image's build age and
  flags containers that run an outdated image ("newer image", "source changed"). The source check
  covers the compose build context only, and registry versions are not checked.
- Outside the knowledge base: the developer-cockpit `README.md` Docker row and notes, covering the
  same behaviour and limits.
