# Tasks — SPEC-0085: Add Kubernetes tab for Docker Desktop cluster

> **Stage 3 of 3 — the executable plan.** The implement stage works top to bottom and ticks each
> box only when its `verify:` check passes. Keep tasks small (one focused change, about one
> red→green cycle) and in dependency order:
>
> 1. Contracts (oms-contracts) and regeneration
> 2. Migration (new Liquibase changelog)
> 3. Behaviour, one task per AC or slice: write the failing test, implement, make it green
> 4. Wiring: API, messaging, configuration
> 5. Observability (logs, metrics)
> 6. Knowledge base and docs
> 7. Full verification (`spec verify`)
>
> Format, which the gate parses:
>
> ```
> - [ ] **T-1** Imperative summary (AC-1, AC-2)
>   - files: path/one.java, path/two.yaml
>   - verify: `./gradlew test --tests 'org.example.oms…SomeTest'` passes
> ```
>
> Every AC must be covered by at least one task, and every task needs a `verify:` line. Tasks may
> be added during implementation; record why under Notes.

## Tasks

- [x] **T-1** Add the shared Kubernetes types (`src/shared/types/kubernetes.ts`) and the optional `kubernetesContext` / `kubectlPath` settings (AC-1, AC-6)
  - files: ../developer-cockpit/src/shared/types/kubernetes.ts, ../developer-cockpit/src/shared/types/config.ts
  - verify: `cd ../developer-cockpit && npm run typecheck` exits 0
- [x] **T-2** KubernetesService contexts, status and errors, test first: write the AC-6 context-selection, AC-1 status and AC-7 kubectl-missing / unreachable / invalid-name tests, see them fail, then implement `contexts`, `status`, the kubectl runner (`--context`, `--request-timeout=10s`, no shell) and name validation (AC-1, AC-6, AC-7)
  - files: ../developer-cockpit/src/main/services/KubernetesService.ts, ../developer-cockpit/test/main/KubernetesService.test.ts
  - verify: `cd ../developer-cockpit && npx vitest run test/main/KubernetesService.test.ts` passes
- [x] **T-3** KubernetesService namespaces and lists, test first: the AC-1 pods (all namespaces), AC-2 `-n`, AC-3 kubectl-like status and health, and AC-4 deployments/services mapping tests, then `namespaces` and `list` (AC-1, AC-2, AC-3, AC-4)
  - files: ../developer-cockpit/src/main/services/KubernetesService.ts, ../developer-cockpit/test/main/KubernetesService.test.ts
  - verify: `cd ../developer-cockpit && npx vitest run test/main/KubernetesService.test.ts` passes
- [x] **T-4** KubernetesService logs, test first: the AC-5 tail-200 / container / failure test, then `logs` (AC-5)
  - files: ../developer-cockpit/src/main/services/KubernetesService.ts, ../developer-cockpit/test/main/KubernetesService.test.ts
  - verify: `cd ../developer-cockpit && npx vitest run test/main/KubernetesService.test.ts` passes
- [x] **T-5** `k8s:*` IPC with the enabled check and the saved context, test first (`test/main/kubernetes.ipc.test.ts`: disabled → no kubectl call; saved context passed), then `kubernetes.ipc.ts`, registration in `src/main/index.ts`, preload `window.cockpit.k8s` and the `ipc.ts` types (AC-6, AC-7)
  - files: ../developer-cockpit/src/main/ipc/kubernetes.ipc.ts, ../developer-cockpit/src/main/index.ts, ../developer-cockpit/src/main/preload.ts, ../developer-cockpit/src/shared/types/ipc.ts, ../developer-cockpit/test/main/kubernetes.ipc.test.ts
  - verify: `cd ../developer-cockpit && npx vitest run test/main/kubernetes.ipc.test.ts && npm run typecheck` passes
- [x] **T-6** Age helper, test first: `test/renderer/k8sAge.test.ts`, then `src/renderer/lib/k8sAge.ts` (AC-1)
  - files: ../developer-cockpit/src/renderer/lib/k8sAge.ts, ../developer-cockpit/test/renderer/k8sAge.test.ts
  - verify: `cd ../developer-cockpit && npx vitest run test/renderer/k8sAge.test.ts` passes
- [x] **T-7** Store and view, header + pods + namespace filter + highlights, test first: the AC-1, AC-2, AC-3 and AC-7 KubernetesView tests, see them fail, then `stores/kubernetes.ts`, `views/kubernetes/KubernetesView.tsx` and the ContentArea mapping (AC-1, AC-2, AC-3, AC-7)
  - files: ../developer-cockpit/src/renderer/stores/kubernetes.ts, ../developer-cockpit/src/renderer/views/kubernetes/KubernetesView.tsx, ../developer-cockpit/src/renderer/components/layout/ContentArea.tsx, ../developer-cockpit/test/renderer/KubernetesView.test.tsx
  - verify: `cd ../developer-cockpit && npx vitest run test/renderer/KubernetesView.test.tsx` passes
- [x] **T-8** Deployments/services sub-tabs, pod logs panel, context switch and refresh, test first: the AC-4, AC-5, AC-6 and AC-8 KubernetesView tests, then the sub-tabs, log panel, context selector (saving `kubernetesContext`) and the 5 s refresh with in-flight skip (AC-4, AC-5, AC-6, AC-8)
  - files: ../developer-cockpit/src/renderer/stores/kubernetes.ts, ../developer-cockpit/src/renderer/views/kubernetes/KubernetesView.tsx, ../developer-cockpit/test/renderer/KubernetesView.test.tsx
  - verify: `cd ../developer-cockpit && npx vitest run test/renderer/KubernetesView.test.tsx` passes
- [x] **T-9** Docs: cockpit README (views table row + a Kubernetes section with limits) and a "## Kubernetes" section in oms-knowledge-base/tools/developer-cockpit.md
  - files: ../developer-cockpit/README.md, oms-knowledge-base/tools/developer-cockpit.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` reports no errors other than the two pre-existing ADR-006 OMS-SRC errors, and `grep -l "docker-desktop" ../developer-cockpit/README.md oms-knowledge-base/tools/developer-cockpit.md` lists both files
- [x] **T-10** Run spec verify
  - verify: `node specs/tools/spec.mjs verify SPEC-0085` exits 0

## Notes

- All code lives in the sibling repository `../developer-cockpit`.
- Before T-10, check the service against the live `docker-desktop` cluster: compile the main
  process and call `KubernetesService` (status, pods in all namespaces, `kube-system` deployments
  and services, one coredns log tail). Record the output here.
- SPEC-0086 (blocked for design review) later turns cockpit tickets into `DC-` tickets in their own
  repository. This ticket finishes in oms either way.
- T-2 to T-4 were done as one red→green cycle: the whole KubernetesService test file (10 tests) was
  written and seen failing (module missing), then the service was implemented. Each task's verify
  (the same test file) passed.
- T-7 and T-8 were also done as one red→green cycle: all nine KubernetesView tests were written and
  seen failing (module missing), then the store and view were implemented. They passed together.
- Live check (2026-12-01) of the compiled `KubernetesService` against `docker-desktop`:
  - contexts `[docker-desktop]`, selected `docker-desktop`;
  - status `v1.36.1`, 1/1 nodes ready;
  - 9 pods in all namespaces, e.g. `coredns-589f44dc88-5gm7p` kube-system Running 1/1, 0 restarts,
    on `desktop-control-plane`;
  - `kube-system` deployments: `coredns` 2/2, 2, 2;
  - services `kubernetes` `443/TCP` and `kube-dns` `53/UDP,53/TCP,9153/TCP`;
  - a coredns log tail of 6 lines;
  - unknown context → `unavailable` with "error: context "nope-ctx" does not exist".
- Verify round 1, independent review NOT MET → implement reopened. Fixed test-first, each test seen
  failing before the fix:
  - `kubernetesContext`/`kubectlPath` are now kept by `ConfigService.load()` (AC-6 restart path).
  - The failure reason is shown over kept data (AC-7).
  - `refresh()` recovers from a failed start.
  - The context save failure is tolerated.
  - The kubectl-like STATUS now covers Terminating, Init: and Evicted.
  See design.md → Alternatives & Decisions, "Changed during implementation".
