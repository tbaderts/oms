# Design — SPEC-0085: Add Kubernetes tab for Docker Desktop cluster

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

All code is in the sibling repository `../developer-cockpit` (Electron + React + TypeScript,
vitest). Paths below are relative to it.

- **Today:**
  - `src/renderer/components/layout/ContentArea.tsx:31` maps `kubernetes` to `<PlaceholderView name="Kubernetes" />`.
  - `src/renderer/stores/navigation.ts:40` has the nav entry (Infrastructure group, icon `Ship`).
  - `src/shared/types/config.ts` has `infrastructure.kubernetesEnabled` (default `false`), and
    Settings → Infrastructure has its switch (`SettingsView.tsx:396`). Nothing else reads it.
- **Closest example: the Docker view (SPEC-0043, extended by SPEC-0084).** It has:
  - `src/main/services/DockerService.ts`: an injected `execFile` and a 10 s timeout, returns
    `{ ok, code, message, … }` and never throws;
  - `src/main/ipc/docker.ipc.ts`: checks the enabled flag, then `ok:false, code:'disabled'`;
  - `src/main/index.ts:153`: registration with `configService`;
  - `src/main/preload.ts:108` and `src/shared/types/ipc.ts:178`: `window.cockpit.docker`;
  - `src/renderer/stores/docker.ts`: zustand, with `connectionLost` that keeps the last good list;
  - `src/renderer/views/docker/DockerView.tsx`: `setInterval` refresh cleared on unmount, a
    disabled notice, and a log panel;
  - tests: `test/main/DockerService.test.ts` (CLI-shaped fake), `test/main/docker.ipc.test.ts`,
    `test/renderer/DockerView.test.tsx`.
- **Settings persistence:** `useConfigStore().saveConfig(config)` → `window.cockpit.config.save`,
  saved in `~/.developer-cockpit/config.json`. This is the same path the Settings view uses.
- **kubectl on this machine:** v1.36.1, context `docker-desktop` (current, and the only one).
  Shapes checked:
  - `kubectl version -o json` → `.serverVersion.gitVersion`;
  - `get pods -o json` → `.items[].metadata{name,namespace,creationTimestamp}`, `.spec{nodeName,containers[].name}`,
    `.status{phase,containerStatuses[]{name,ready,restartCount,state{waiting{reason}|running|terminated{reason}}}}`;
  - `get svc -o json` → `.spec{type,clusterIP,ports[]{port,protocol,nodePort?}}`.
- **Read:** proposal.md, the cockpit's own `spec/03-features.md` §12 and `spec/04-backend-services.md`
  §2.15 (the planned Kubernetes view), ADR-006.

## Approach

### Shared types (`src/shared/types/kubernetes.ts`, new)

```ts
export type K8sKind = 'pods' | 'deployments' | 'services';
export interface K8sResult<T> { ok: boolean; code?: 'disabled' | 'unavailable' | 'invalid' | 'parse_error'; message?: string; data?: T }
export interface K8sContexts { contexts: string[]; current: string; selected: string }   // selected = the one the view uses
export interface K8sStatus { context: string; serverVersion: string; nodesReady: number; nodesTotal: number }
export interface K8sPod { name: string; namespace: string; status: string; ready: string; restarts: number; created: string; node: string; containers: string[]; healthy: boolean }
export interface K8sDeployment { name: string; namespace: string; ready: string; upToDate: number; available: number; created: string }
export interface K8sService { name: string; namespace: string; type: string; clusterIP: string; ports: string }
```

### `src/main/services/KubernetesService.ts` (new; mirrors `DockerService`)

It is constructed with `(execFile, kubectlPath = 'kubectl')`. Every call goes through
`kubectl --context <ctx> --request-timeout=10s …`, with execFile `timeout: 12_000`. No shell is
used, and each method returns a `K8sResult` without throwing.

| Method | kubectl | Mapping |
|---|---|---|
| `contexts(preferred?)` | `config get-contexts -o name`, `config current-context` | Choose `selected` in this order: `preferred` if it exists; then `docker-desktop` if it exists; then current; then the first one (AC-6). |
| `status(ctx)` | `version -o json`, `get nodes -o json` | `serverVersion.gitVersion`; ready = nodes whose `Ready` condition is `True`. |
| `namespaces(ctx)` | `get namespaces -o json` | Names, sorted. |
| `list(ctx, kind, ns)` | `get pods\|deployments\|services -o json` with `-A` when `ns` is `''`, else `-n <ns>` | Pods, deployments and services as below. |
| `logs(ctx, ns, pod, container?)` | `logs -n <ns> <pod> [-c <container>] --tail=200` | Text. A failure returns kubectl's stderr as `message` (AC-5). |

- **Pods:**
  - `status`, following kubectl's own STATUS column: a container's `state.waiting.reason`
    (e.g. `CrashLoopBackOff`, `ImagePullBackOff`), else its `state.terminated.reason`, else
    `status.phase`.
  - `ready` = `<ready containers>/<containers>`; `restarts` = the sum of `restartCount`.
  - `healthy = (status === 'Running' && all ready) || status === 'Succeeded'`.
  - `containers` = `spec.containers[].name`.
- **Deployments:** `ready = <status.readyReplicas ?? 0>/<spec.replicas ?? 0>`, `upToDate =
  status.updatedReplicas ?? 0`, `available = status.availableReplicas ?? 0`.
- **Services:** `ports = spec.ports.map(p => p.nodePort ? `${p.port}:${p.nodePort}/${p.protocol}` : `${p.port}/${p.protocol}`).join(',')`,
  as kubectl prints them.
- **Errors:**
  - ENOENT → `unavailable` "kubectl not found on PATH".
  - Another error → `unavailable` with kubectl's stderr, first line (for example "Unable to
    connect to the server: …"). Logged with `console.warn('[k8s] …')`.
  - Unparseable JSON → `parse_error`.
  - Arguments (context, namespace, pod, container) are checked against Kubernetes' name rules,
    `/^[a-z0-9]([-a-z0-9.]*[a-z0-9])?$/` (context names: `/^[\w.@:/-]+$/`). Anything else → `invalid`.

### IPC (`src/main/ipc/kubernetes.ipc.ts`, new)

- Channels: `k8s:contexts`, `k8s:status`, `k8s:namespaces`, `k8s:list`, `k8s:logs`.
- Each one first checks `configService.getConfig().infrastructure.kubernetesEnabled`. When it is
  off, it returns `{ ok:false, code:'disabled' }` without calling kubectl (AC-7).
- `k8s:contexts` passes `infrastructure.kubernetesContext` as `preferred`.
- Registered in `src/main/index.ts` next to Docker, with `kubectlPath` from config.
- Preload: `window.cockpit.k8s.{contexts,status,namespaces,list,logs}`; types in `ipc.ts`.

### Config (`src/shared/types/config.ts`)

`InfrastructureConfig` gains `kubernetesContext?: string` (the context picked in the view, AC-6)
and `kubectlPath?: string` (like `dockerPath`). Defaults are unchanged.

### Store (`src/renderer/stores/kubernetes.ts`, new; mirrors `docker.ts`)

- **State:** `disabled`, `contexts`, `context`, `namespaces`, `namespace` (`''` = all), `kind`,
  `status`, `items` per kind, `error`, `connectionLost`, `logs` panel state (`pod`, `container`,
  `text`, `error`).
- **Actions:**
  - `init()`: contexts, then status, namespaces and the current list.
  - `refresh()`: the status and the current kind's list (AC-8).
  - `setNamespace(ns)`, `setKind(k)`: refetch the list.
  - `setContext(ctx)`: save `infrastructure.kubernetesContext` through the config store, then
    `init()` again (AC-6).
  - `showLogs(pod, container?)`, `clearLogs()`.
- **On failure:** if there was data, set `connectionLost` and keep it; otherwise set `error`
  (AC-7).

### View (`src/renderer/views/kubernetes/KubernetesView.tsx`, new)

- **Disabled:** "Kubernetes is disabled. Enable it in Settings → Infrastructure."
- **Header:**
  - a context `<select aria-label="Context">`;
  - the cluster summary, for example "v1.36.1 · 1/1 nodes ready";
  - a namespace `<select aria-label="Namespace">`, with "All namespaces" first.
- **Sub-tabs:** buttons Pods, Deployments and Services, each with `aria-pressed`.
- **Tables:**
  - Pods: Name (a button that opens the logs), Namespace, Status, Ready, Restarts, Age, Node.
    - Status cell, when `!healthy`: red text and `data-testid="k8s-unhealthy-<ns>-<name>"`.
    - Restarts cell, when > 0: amber and `data-testid="k8s-restarts-<ns>-<name>"`.
  - Deployments and Services tables with the columns above. Age is a relative age ("66 m",
    "3 h", "2 d").
- **Log panel** under the table, like Docker's:
  - a container `<select>` when the pod has more than one container;
  - the log text, or the error.
- **Refresh:** `setInterval(refresh, 5000)` on mount, cleared on unmount (AC-8). `refresh` doesn't
  reset the selections.
- **Errors:** "Cluster not reachable: <reason>", shown as a banner while there is no data, and as
  an amber "Connection lost — retrying…" bar over kept data (AC-7).
- `ContentArea.tsx`: lazily load `KubernetesView` in place of the placeholder.

Age formatting reuses nothing from SPEC-0084's `imageAge` (different wording). A small
`formatK8sAge(created, now)` goes in `src/renderer/lib/k8sAge.ts`.

```mermaid
sequenceDiagram
  participant V as KubernetesView
  participant S as kubernetes store
  participant I as kubernetes.ipc
  participant K as KubernetesService
  participant C as kubectl
  V->>S: init() on mount
  S->>I: k8s:contexts
  I->>K: contexts(saved choice)
  K->>C: config get-contexts / current-context
  S->>I: k8s:status, k8s:namespaces, k8s:list(pods, all)
  I->>K: …
  K->>C: --context ctx --request-timeout=10s get … -o json
  loop every 5 s while mounted
    V->>S: refresh() (status + current kind)
  end
```

| What Changes bullet | Where |
|---|---|
| Real view replaces placeholder | `ContentArea.tsx` → `KubernetesView` |
| Cluster header | `status()` → header |
| Context, default `docker-desktop`, remembered | `contexts(preferred)` + `setContext` → config `kubernetesContext` |
| Namespace filter | `namespaces()` + `list(…, ns)` |
| Pods / Deployments / Services | `list(kind)` + three tables |
| Pod logs | `logs()` + log panel |
| Refresh, disabled, unreachable | view interval; IPC enabled check; store `connectionLost`/`error` |
| Project-neutral | no project names (the `noProjectSpecifics` test guards `src/`) |

## Contract Changes

None to OMS contracts. These are new cockpit-internal IPC channels (`k8s:*`) and types, and the
existing channels are unchanged.

## Data & Persistence

None in OMS. The cockpit's local settings file gains two optional fields
(`infrastructure.kubernetesContext`, `infrastructure.kubectlPath`). A missing field means the
default, so existing settings files still load.

## Events & Messaging

None. Nothing touches `order_events`, the outbox or Kafka.

## Domain, State & Orchestration

None. This is a read-only view of a Kubernetes cluster in a desktop tool.

## Alternatives & Decisions

- **Decision: use the `kubectl` CLI through the injected `execFile`.** Rejected:
  `@kubernetes/client-node`, the official library that the cockpit's `spec/09-tech-stack-options.md`
  lists. Reasons:
  - it's a large new dependency (P-17);
  - its auth plugins and exec credentials differ from kubectl's;
  - kubectl is already installed wherever a local cluster is;
  - the CLI path matches `DockerService` exactly, including its test seam.
  Cost: one process per call. That is fine at a 5 s refresh with two or three calls per tick.
- **Decision: refresh only the status and the selected sub-tab.** Rejected: fetching all three
  kinds every 5 s, which is three times the calls for data that isn't on screen.
- **Decision: pass `--request-timeout=10s` and set an execFile timeout of 12 s.** kubectl's own
  timeout gives a clean error message, and the execFile timeout is a backstop. This matches the
  Docker 10 s budget (AC-7).
- **Decision: compute the pod status like kubectl's STATUS column.** Rejected: `status.phase`
  alone, which says `Running` for a pod in `CrashLoopBackOff` and would hide exactly what AC-3 is
  about.
- **Decision: remember the context in the cockpit's personal settings, not in `cockpit.yaml`.**
  Which cluster you look at is per developer, not per project.
- **Changed during implementation (review fixes, after the implement stage was reopened):**
  - **Persisting the optional settings.** `ConfigService.load()` dropped every `infrastructure` key
    missing from `DEFAULT_CONFIG` (except `dockerPath`), which wiped `kubernetesContext` and
    `kubectlPath` on restart and broke AC-6. It now keeps a named set of optional keys
    (`OPTIONAL_INFRASTRUCTURE_KEYS`). Test: `ConfigService.test.ts` › "keeps the optional Docker
    and Kubernetes settings across a restart".
  - **AC-7 reason.** The connection-lost bar now reads "Cluster not reachable: <reason> —
    retrying…" over the kept data, not just "Connection lost".
  - **Recovery.** `refresh()` retries the start when the first `contexts` call failed.
  - **Saving.** `setContext` keeps loading the cluster if saving the choice fails.
  - **Pod STATUS** now also follows kubectl for `Terminating` (deletionTimestamp), `Init:<reason>`
    and pod-level reasons such as `Evicted`.
- **Dependencies:** none added.

## Risks & Mitigations

- **A slow or unreachable cluster** could block refreshes. Each call is bounded at 10–12 s, and the
  store keeps the last data (`connectionLost`). Overlapping refreshes are skipped: `refresh()`
  returns at once while one is in flight.
- **Many pods (`-A` on a large cluster)** make the JSON large. execFile gets `maxBuffer: 32 MiB`.
  A local cluster is the target.
- **Command injection:** values go to execFile as arguments with no shell, and they are also checked
  against Kubernetes name rules (P-16).
- **kubeconfig with exec credentials** (cloud clusters) may prompt or be slow. That is out of scope:
  local clusters are the target, and errors are shown.

## Test Strategy

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | unit (main) | `test/main/KubernetesService.test.ts` › "status reports the server version and ready nodes (SPEC-0085 AC-1)", "lists pods across all namespaces with ready, restarts, age and node (SPEC-0085 AC-1)" | The kubectl args (`--context docker-desktop`, `-A`, `-o json`) and the mapping of the real JSON shapes. |
| AC-1 | unit (renderer) | `test/renderer/KubernetesView.test.tsx` › "SPEC-0085 AC-1: shows the context, cluster summary and pods" | The header shows `docker-desktop`, "v1.36.1", "1/1 nodes ready"; the rows show name, namespace, status, ready, restarts, age and node. |
| AC-2 | unit (main) | `KubernetesService.test.ts` › "lists one namespace with -n (SPEC-0085 AC-2)" | `-n kube-system` instead of `-A`. |
| AC-2 | unit (renderer) | `KubernetesView.test.tsx` › "SPEC-0085 AC-2: filters by namespace and back to all" | Picking `kube-system` calls `list` with `kube-system` and shows only its rows; "All namespaces" again calls it with `''`. |
| AC-3 | unit (main) | `KubernetesService.test.ts` › "derives the status like kubectl and marks unhealthy pods (SPEC-0085 AC-3)" | Waiting `CrashLoopBackOff` → status `CrashLoopBackOff`, `healthy:false`; `Pending` → unhealthy; Running and all ready → healthy; `Succeeded` → healthy. |
| AC-3 | unit (renderer) | `KubernetesView.test.tsx` › "SPEC-0085 AC-3: highlights restarts and unhealthy pods only" | The unhealthy/restarts test ids are present for the bad pod and absent for the healthy one. |
| AC-4 | unit (main) | `KubernetesService.test.ts` › "maps deployments and services like kubectl (SPEC-0085 AC-4)" | `2/2` ready, up-to-date, available; ports `53/UDP,53/TCP,9153/TCP`; NodePort `80:30080/TCP`. |
| AC-4 | unit (renderer) | `KubernetesView.test.tsx` › "SPEC-0085 AC-4: shows deployments and services sub-tabs" | Switching the sub-tab calls `list('deployments'…)` / `list('services'…)` and renders the columns. |
| AC-5 | unit (main) | `KubernetesService.test.ts` › "fetches the last 200 log lines of a pod container (SPEC-0085 AC-5)" | `logs -n ns pod -c c --tail=200`; a failure gives `ok:false` with kubectl's message. |
| AC-5 | unit (renderer) | `KubernetesView.test.tsx` › "SPEC-0085 AC-5: opens pod logs and switches container" | Clicking a pod name shows the logs. With 2 containers there's a selector defaulting to the first, and changing it refetches. An error message is shown. |
| AC-6 | unit (main) | `KubernetesService.test.ts` › "selects the saved context, else docker-desktop, else the current one (SPEC-0085 AC-6)" | The three fallbacks, and a saved but missing context is ignored. |
| AC-6 | unit (renderer) | `KubernetesView.test.tsx` › "SPEC-0085 AC-6: switching context reloads and saves the choice" | Picking `k3d-dev` calls `saveConfig` with `kubernetesContext:'k3d-dev'` and refetches with that context. |
| AC-6 | unit (main) | `test/main/kubernetes.ipc.test.ts` › "k8s:contexts passes the saved context (SPEC-0085 AC-6)" | The saved config value reaches `contexts()`. |
| AC-7 | unit (main) | `kubernetes.ipc.test.ts` › "returns disabled without calling kubectl when Kubernetes is off (SPEC-0085 AC-7)"; `KubernetesService.test.ts` › "reports kubectl missing or the cluster unreachable (SPEC-0085 AC-7)", "rejects names that are not Kubernetes names (SPEC-0085 AC-7)" | No execFile call when disabled; ENOENT → "kubectl not found"; a connect error → `unavailable` with the reason; `--request-timeout=10s` on every call; invalid names → `invalid`. |
| AC-7 | unit (renderer) | `KubernetesView.test.tsx` › "SPEC-0085 AC-7: disabled notice, unreachable banner, and kept data on a lost connection" | The three states. |
| AC-8 | unit (renderer) | `KubernetesView.test.tsx` › "SPEC-0085 AC-8: refreshes the selected sub-tab every 5 s and stops on unmount" | With fake timers: `list` is called again after 5 s with the same kind and namespace, and the selections are unchanged; no more calls after unmount. |
| all | unit (renderer) | `test/renderer/k8sAge.test.ts` › "formats seconds, minutes, hours and days" | The relative age used in the tables. |

The module's verify (`npm run typecheck`, `npm test` in `../developer-cockpit`) runs all of them.
Before verify, a manual check against the live `docker-desktop` cluster is recorded in tasks.md.

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No OpenAPI/Avro. These are cockpit-internal IPC types. |
| P-02 | Specification before code, generated models only | n/a | No contract-generated models. |
| P-03 | Never edit generated code | comply | No generated files are touched. |
| P-04 | Contracts evolve compatibly | comply | New IPC channels and two optional settings fields only. Nothing existing changes shape. |
| P-05 | Every state change is recorded in the event log | n/a | No order state. Read-only cluster view. |
| P-06 | Kafka only through the transactional outbox | n/a | No Kafka. |
| P-07 | Schema changes through new Liquibase changesets | n/a | No database. |
| P-08 | Concurrency and idempotency are explicit | comply | Read-only. Overlapping refreshes are skipped while one is in flight, so no stale response overwrites a newer one. |
| P-09 | Commands and queries stay separate | n/a | No OMS APIs. The view only queries. |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No order state. |
| P-11 | Layering and conventions | comply | Service → IPC → preload → store → view, mirroring the Docker view file for file. |
| P-12 | Jackson 3 only | n/a | No Java. |
| P-13 | Errors and validation follow the framework specs | comply | Typed `K8sResult` with `code`/`message`; no throwing over IPC; input names validated; failures shown in the view and logged. |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Every AC is mapped to vitest tests above, written before the code. |
| P-15 | Observability | comply | Failures are logged with `console.warn('[k8s] …')`, as the Docker service does. |
| P-16 | Security | comply | No secrets. The kubeconfig stays kubectl's concern. No shell; names are validated; only read verbs run (`get`, `version`, `config get-contexts/current-context`, `logs`). |
| P-17 | Simplicity and dependencies | comply | No new dependency (kubectl CLI over the client library, see Alternatives & Decisions). Three resource kinds, read-only. |
| P-18 | Modules build standalone | comply | Only developer-cockpit code changes. `spec verify` runs its typecheck and tests. |
| P-19 | Documentation follows behaviour | comply | Cockpit README (Kubernetes view) and `oms-knowledge-base/tools/developer-cockpit.md`. |

## Knowledge Base Updates

- `oms-knowledge-base/tools/developer-cockpit.md`: a new "## Kubernetes" section covering:
  - the read-only view of a local cluster: context (default `docker-desktop`, k3d contexts
    selectable), namespaces, pods, deployments, services and pod logs;
  - "Kubernetes Enabled" in Settings;
  - the limits: no actions, no log streaming, no other resource kinds.
- Outside the knowledge base: the developer-cockpit `README.md` views table and a Kubernetes
  section.
