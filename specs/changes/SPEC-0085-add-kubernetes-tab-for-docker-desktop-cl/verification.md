# Verification — SPEC-0085: Add Kubernetes tab for Docker Desktop cluster

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

Tests are vitest in `../developer-cockpit`. They ran in `npm test` (evidence/developer-cockpit-2.log:
793 tests passed, 16 skipped, after the review fixes). The SPEC-0085 tests now number 28:
KubernetesService 11, kubernetes.ipc 3, k8sAge 2, KubernetesView 10, plus 1 ConfigService
persistence test added after review. A live check against the
running `docker-desktop` cluster is recorded in tasks.md Notes.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | Header shows context, version, "1/1 nodes ready"; Pods table for all namespaces with name, namespace, status, ready, restarts, age, node | `KubernetesService.test.ts` › "status reports the server version and ready nodes (SPEC-0085 AC-1)" (`--context docker-desktop --request-timeout=10s` on every call), "lists pods across all namespaces with ready, restarts, age and node (SPEC-0085 AC-1)" (`get pods -A -o json`, mapping). `KubernetesView.test.tsx` › "SPEC-0085 AC-1: shows the context, cluster summary and pods" (context select value, summary text "v1.36.1 · 1/1 nodes ready", the seven cells of a row). Live: `v1.36.1`, 1/1 ready, 9 pods | PASS |
| AC-2 | Namespace filter, then back to all | `KubernetesService.test.ts` › "lists one namespace with -n (SPEC-0085 AC-2)". `KubernetesView.test.tsx` › "SPEC-0085 AC-2: filters by namespace and back to all" (`list(…, 'kube-system')` hides `default/web`; `''` shows it again) | PASS |
| AC-3 | Restarts > 0 and non-Running/Succeeded statuses highlighted; healthy pods not | `KubernetesService.test.ts` › "derives the status like kubectl and marks unhealthy pods (SPEC-0085 AC-3)" (CrashLoopBackOff, ContainerCreating, OOMKilled unhealthy; Completed/Succeeded and Running healthy). `KubernetesView.test.tsx` › "SPEC-0085 AC-3: highlights restarts and unhealthy pods only" | PASS |
| AC-4 | Deployments (ready/desired, up-to-date, available, age) and Services (type, cluster IP, ports like `53/UDP,53/TCP,9153/TCP`) | `KubernetesService.test.ts` › "maps deployments and services like kubectl (SPEC-0085 AC-4)" (`2/2`, `0/0`, NodePort `80:30080/TCP`, headless). `KubernetesView.test.tsx` › "SPEC-0085 AC-4: shows deployments and services sub-tabs" (cells per row, `aria-pressed`). Live: `coredns` 2/2, `kube-dns` `53/UDP,53/TCP,9153/TCP` | PASS |
| AC-5 | Click a pod: last 200 lines; container choice for multi-container pods, first by default; error shown | `KubernetesService.test.ts` › "fetches the last 200 log lines of a pod container (SPEC-0085 AC-5)" (`logs -n ns pod [-c c] --tail=200`; NotFound message). `KubernetesView.test.tsx` › "SPEC-0085 AC-5: opens pod logs and switches container" (default `app`, switch to `sidecar`, no selector for one container, error text). Live: a coredns tail | PASS |
| AC-6 | Context selector reloads and is remembered; default `docker-desktop`, else current | `KubernetesService.test.ts` › "selects the saved context, else docker-desktop, else the current one (SPEC-0085 AC-6)" (also: a missing saved context is ignored; no current → first). `kubernetes.ipc.test.ts` › "k8s:contexts passes the saved context (SPEC-0085 AC-6)" (the saved `kubernetesContext` from config wins at the next start). `ConfigService.test.ts` › "keeps the optional Docker and Kubernetes settings across a restart (SPEC-0085 AC-6)" (the value survives a reload, in memory and on disk; added after review). `KubernetesView.test.tsx` › "SPEC-0085 AC-6: switching context reloads and saves the choice" (status, namespaces and list refetched for `k3d-dev`; `config.save` with `kubernetesContext: 'k3d-dev'`) | PASS |
| AC-7 | Disabled: notice and no cluster call. kubectl missing or cluster unreachable (10 s): "Cluster not reachable" with reason, last data kept, app responsive | `kubernetes.ipc.test.ts` › "returns disabled without calling kubectl when Kubernetes is off (SPEC-0085 AC-7)". `KubernetesService.test.ts` › "reports kubectl missing or the cluster unreachable (SPEC-0085 AC-7)", "rejects names that are not Kubernetes names (SPEC-0085 AC-7)". `KubernetesView.test.tsx` › "SPEC-0085 AC-7: disabled notice without cluster calls", "SPEC-0085 AC-7: unreachable banner, and kept data on a lost connection" (with data kept, the bar reads "Cluster not reachable: <reason> — retrying…"), "SPEC-0085 AC-7: recovers on the next refresh when the first contexts call failed (review)". The 10 s bound is `--request-timeout=10s` (asserted in the AC-1 status test), with a 12 s execFile backstop. Responsiveness: kubectl runs asynchronously in the main process | PASS |
| AC-8 | Every 5 s the selected sub-tab is refetched without losing selections; stops when the tab is left | `KubernetesView.test.tsx` › "SPEC-0085 AC-8: refreshes the selected sub-tab every 5 s and stops on unmount" (fake intervals: one refetch of `deployments` in `kube-system` after 5 s with the selections intact; no calls in the 15 s after unmount) | PASS |

## Goal Assessment

Goal: "for the kubernetes tab, we could do a first simple version and interface with the docker
kubernetes cluster/installation".

- The Kubernetes tab is no longer a placeholder. It talks to Docker Desktop's cluster
  (`docker-desktop`, the default) and shows what runs there: version, nodes, pods with health,
  deployments, services and pod logs. That was verified live against the running cluster.
- It is deliberately a **first simple version**: read-only, three resource kinds, no streaming. The
  approved proposal scoped it that way.
- The context selector also covers ADR-006's k3d cluster, at no extra cost.
- No gap against the goal.

## Policy Review

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No OpenAPI/Avro. Cockpit-internal IPC types only. |
| P-02 | Specification before code, generated models only | N/A | No contract-generated models. |
| P-03 | Never edit generated code | PASS | No generated files in the diff. `dist/` is git-ignored. |
| P-04 | Contracts evolve compatibly | PASS | New `k8s:*` channels and two optional settings fields. Existing shapes are unchanged, and the whole suite passes. |
| P-05 | Every state change is recorded in the event log | N/A | No order state. |
| P-06 | Kafka only through the transactional outbox | N/A | No Kafka. |
| P-07 | Schema changes through new Liquibase changesets | N/A | No database. |
| P-08 | Concurrency and idempotency are explicit | PASS | Read-only. `refresh()` skips while one is running (`busy`). Responses for a context, kind or namespace that changed in the meantime are dropped, as are log responses for a pod or container that is no longer selected. |
| P-09 | Commands and queries stay separate | N/A | No OMS APIs. |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No order state. |
| P-11 | Layering and conventions | PASS | Service → IPC → preload → store → view, file for file like the Docker view. Injected execFile; typed results. |
| P-12 | Jackson 3 only | N/A | No Java. |
| P-13 | Errors and validation follow the framework specs | PASS | `K8sResult` `ok/code/message`; IPC never rejects; argument types and Kubernetes names validated; failures shown in the view and logged. |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Each test file was written and seen failing before its code (tasks.md Notes: T-2 to T-4 and T-7 to T-8 were each done as one red→green cycle). Every AC is mapped above. |
| P-15 | Observability | PASS | `console.warn('[k8s] … failed: …')`, as the Docker service does. |
| P-16 | Security | PASS | No secrets. No shell. Context, namespace, pod and container names are validated before kubectl runs, and kinds are whitelisted. Only read verbs run. |
| P-17 | Simplicity and dependencies | PASS | No new dependency (kubectl CLI instead of `@kubernetes/client-node`, as decided in design.md). |
| P-18 | Modules build standalone | PASS | developer-cockpit `npm run typecheck` and `npm test` exit 0 (evidence). okf-check: no new errors. |
| P-19 | Documentation follows behaviour | PASS | `oms-knowledge-base/tools/developer-cockpit.md` "## Kubernetes", and the cockpit README views row and Kubernetes section. |

## Independent Review

**Round 1: NOT MET.** The spec-reviewer proved AC-1 to AC-5 and AC-8, and found:

1. **[blocking] AC-6 restart path broken.** `ConfigService.load()` deleted every `infrastructure`
   key missing from `DEFAULT_CONFIG` except `dockerPath`, so `kubernetesContext` and `kubectlPath`
   were stripped on the next start. The reviewer reproduced it with a compiled ConfigService.
   **Fixed** after reopening implement: a named `OPTIONAL_INFRASTRUCTURE_KEYS` set. New test
   `ConfigService.test.ts` › "keeps the optional Docker and Kubernetes settings across a restart
   (SPEC-0085 AC-6)", red before the fix and green after.
2. **[major] AC-7 reason lost once data was kept.** Only "Connection lost — retrying…" was shown.
   **Fixed:** the bar reads "Cluster not reachable: <reason> — retrying…", and the AC-7 view test
   asserts that exact text.
3. **[minor] No recovery when the first `contexts` call failed.** **Fixed:** `refresh()` retries
   `init()`. New test "recovers on the next refresh when the first contexts call failed".
4. **[minor] STATUS fidelity.** **Fixed:** `Terminating`, `Init:<reason>` and pod-level reasons
   (`Evicted`). New KubernetesService test.
5. **[minor] A failed context save left the view empty; `logContainer` was not reset.** **Fixed:**
   the save is wrapped and the cluster loads either way, and `logContainer` is reset.

**Round 2 (re-review after the fixes): MET.** All five findings are resolved. The reviewer
reproduced the restart persistence again (the value is now kept) and re-ran 44/44 tests across the
five affected files. It added two informational findings:
- The evidence fingerprint didn't change between runs, although cockpit code did. It is computed
  over the oms working tree only, not the sibling repository. The fresh timestamp and the higher
  test count show the evidence is current. This is recorded as a follow-up for SPEC-0086.
- This section was pending; it is now resolved.

## Automated Evidence

`evidence/last-run.json`, ran 2026-12-01T10:46:28Z after the review fixes, result **pass**:
- Modules: developer-cockpit, oms-knowledge-base.
- Policy check (changes since main, merge-base e8f56ea2): no errors, no warnings.
- `npm run typecheck`: exit 0 (evidence/developer-cockpit-1.log).
- `npm test`: exit 0. 793 tests passed, 16 skipped (evidence/developer-cockpit-2.log).

The first run (10:39:31Z, 790 passed) came before the review fixes. The live check was re-run after
the fixes and matched the earlier output (tasks.md Notes).

## Follow-ups

- The verify evidence fingerprint covers only the oms working tree, not a sibling-repository
  module such as developer-cockpit. This belongs with SPEC-0086 (tickets per repository, where the
  code and the fingerprint are in the same repository).

- Actions with confirmation (delete pod, scale and restart deployment), live log following
  (`logs -f` streamed over IPC), pod events, and more resource kinds (StatefulSets, Jobs, operator
  resources for ADR-006's CloudNativePG/Strimzi), if wanted.
- A `kubectlPath` field in Settings → Infrastructure. The setting is honoured and now survives
  restarts, but the Settings view has no input for it yet (the Docker path has one).

## Verdict

Verdict: GOAL MET
