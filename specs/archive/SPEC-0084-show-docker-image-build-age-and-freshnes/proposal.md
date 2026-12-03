# Proposal — SPEC-0084: Show Docker image build age and freshness

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

The developer cockpit's Docker view (SPEC-0043, `../developer-cockpit`, `DockerView.tsx` +
`DockerService.ts`) lists every container with its status, health, CPU, memory, ports and uptime.
It gets these from `docker ps -a` and `docker stats`. It says nothing about the **image** a
container runs: when that image was built, whether a newer image exists for its tag, or whether
the code it was built from has changed since. The goal asks for exactly that, "so I don't run on
stale/outdated images".

The gap is real right now. In the OMS stack, the running `oms-core` container's image
(`oms-core:latest`, `sha256:e39d…`) was created on 2026-11-29 at 15:54 UTC, but `oms-core/` last
changed in commit `1f9a28d` on 2026-11-30 (SPEC-0030). The container is serving code that is a
commit behind, and nothing in the cockpit shows it.

Two kinds of staleness happen in day-to-day work:
- **Image rebuilt or pulled, container not recreated.** The tag (`oms-core:latest`) now points to
  a newer image than the one the container runs. `docker compose build` without `up` leaves you
  here.
- **Source changed, image not rebuilt.** The service's compose build context (e.g. `./oms-core`)
  has commits, or uncommitted edits, newer than the image.

Docker already records everything needed: the container's image id and compose labels, the image's
creation time and the tag's current image id, and the compose file's build contexts. Git records
when the context last changed. If we do nothing, people keep debugging old code without knowing it.

## What Changes

- **Image build time.** The Docker view's Image column shows when each container's image was
  built, as a relative age ("built 2 d ago"), with the exact UTC timestamp on hover.
- **Newer image available.** When the container's image id differs from the one its tag
  (`Config.Image`) resolves to now, the row shows a **newer image** badge. The fix is to recreate
  the container.
- **Source changed since build.** For a container started by docker compose from a service with a
  `build:` section, the row shows a **source changed** badge when, after the image was created:
  - a commit touched that service's build context, or
  - an uncommitted file in the context was modified.
  The fix is to rebuild. The badge's hover text gives the newest change's time and, for a commit,
  its short hash and subject.
- **Summary line.** When any container is outdated (newer image or source changed), a line above
  the table says how many: "2 of 19 containers run an outdated image".
- **Partial results instead of failure.** Images pulled from a registry (no compose `build:`) get
  the build time only, with no source check. When the freshness lookup fails (image inspect, compose
  config or git), the container list still shows as it does today, with those fields left blank.
- **The cockpit stays project-neutral.** Everything comes from Docker labels, the compose file and
  git. Nothing is specific to the OMS.

## Scope

### In scope

- Main process: image creation time, the tag's current image id, and compose build-context
  staleness via git, added to the `docker:list` result. Source checks are cached so they don't
  run on every refresh.
- Renderer: the age display, the two badges and the summary line in `DockerView`.
- Unit tests with a mocked `docker`/`git` CLI, as the existing `DockerService` tests do.
- Docs: the cockpit README's Docker section and `oms-knowledge-base/tools/developer-cockpit.md`.

### Out of scope

- **Checking remote registries for newer versions or tags** (e.g. whether `grafana/grafana:13.4.0`
  exists, or `postgres:18.6` has a new digest). This needs network calls, registry credentials and
  rate limits, and it would be its own ticket. "Latest available version" here means the newest
  image available locally for the tag.
- **Buttons to rebuild, pull or recreate containers.** The Docker view stays read-only, as
  SPEC-0043 decided.
- Detecting changes outside a service's build context (for example a shared module that the
  Dockerfile copies in from elsewhere). The check uses the compose `build.context` folder only.
- Kubernetes (SPEC-0085).

## Acceptance Criteria

- **AC-1** — Given a container whose image was created at a known time, when the Docker view loads,
  then that row's Image cell shows the image name and a relative build age ("built 2 d ago"). The
  exact creation timestamp in UTC is the cell's hover text (`title`).
- **AC-2** — Given a running container whose image id differs from the image id its tag resolves
  to now, when the list loads, then the row shows a "newer image" badge. Given a container whose
  image id equals the tag's current image id, the row shows no "newer image" badge.
- **AC-3** — Given a compose-started container whose service has a `build:` context, and a git
  commit touching that context with a commit time later than the image's creation time, when the
  list loads, then the row shows a "source changed" badge. Its hover text includes the commit's
  short hash and subject.
- **AC-4** — Given the compose-built container from AC-3 with no commits after the image creation
  time, but an uncommitted file in its build context modified after the image creation time, when
  the list loads, then the row shows a "source changed" badge, with hover text saying there are
  uncommitted changes. If neither commits nor uncommitted files in the context are newer than the
  image, no badge is shown.
- **AC-5** — Given a container whose image is not built by compose (no `build:` for its service,
  or not started by compose, e.g. `postgres:18.6`), when the list loads, then the row shows the
  build age but no "source changed" badge, and no git command runs for it.
- **AC-6** — Given at least one container with a "newer image" or "source changed" badge, when the
  list loads, then a summary line above the table reads "N of M containers run an outdated image",
  where N counts each such container once. With no outdated containers, no summary line is shown.
- **AC-7** — Given that `docker image inspect`, `docker compose config` or `git` fails or times
  out, when the list loads, then `docker:list` still returns `ok: true` with every container's
  current fields. The freshness fields that could not be found are empty, so no badge and no age
  are shown for them, and no error banner appears.
- **AC-8** — Given the view refreshes every 5 s (the default), when it refreshes repeatedly within
  60 s, then the source check (`docker compose config` and `git`) runs at most once per compose
  project in those 60 s. Image inspection may run on every refresh.

## Impact

| Area | Impact |
|---|---|
| Modules | developer-cockpit (`DockerService`, `docker.ipc.ts`, shared `docker` types, `DockerView`, tests, README); oms-knowledge-base (cockpit tool page) |
| Contracts (OpenAPI / Avro) | none |
| Data (tables, migrations) | none |
| Events / Kafka topics | none |
| Consumers (oms-ui, downstream) | none. `docker:list` gains optional fields, an additive change used only by the cockpit renderer. |
| Knowledge base | `oms-knowledge-base/tools/developer-cockpit.md` (Docker view: build age and outdated badges) |

## Open Questions

- [resolved] Does "latest available version" include newer versions or tags in remote registries?
  → assumption: no, that is deferred. It means the newest image available locally for the
  container's tag, plus the image being current with its source. A registry check needs network,
  credentials and rate-limit handling. It can be a follow-up ticket if you want it.
- [resolved] Which source counts for "source changed"? → assumption: the compose service's
  `build.context` folder, measured by its latest git commit and by uncommitted files' modification
  times. Dockerfile-level knowledge of extra paths is out of scope.
- [resolved] How is "outdated" summarised? → assumption: a container counts as outdated when it has
  either badge. Build age alone (an old but current image) is not outdated.
- [resolved] How often does the source check run? → assumption: cached for 60 s per compose
  project. The 5 s refresh keeps updating status and stats as it does today.
