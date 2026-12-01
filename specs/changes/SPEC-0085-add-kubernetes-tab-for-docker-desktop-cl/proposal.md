# Proposal — SPEC-0085: Add Kubernetes tab for Docker Desktop cluster

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

The developer cockpit (`../developer-cockpit`) already shows a **Kubernetes** entry in its
navigation (Infrastructure group). It opens only a placeholder: `ContentArea.tsx` maps
`kubernetes` to `<PlaceholderView name="Kubernetes" />`. Settings → Infrastructure has a
"Kubernetes Enabled" switch (`infrastructure.kubernetesEnabled`), but nothing reads it. The
cockpit's own design documents (`spec/03-features.md` §12, `spec/04-backend-services.md` §2.15)
plan a Kubernetes view with pods, deployments, services and pod logs. None of it is built.

Docker Desktop's Kubernetes is enabled on this machine: kubeconfig context `docker-desktop`, one
node `desktop-control-plane`, Ready, v1.36.1, with namespaces `default`, `kube-system`,
`kube-public`, `kube-node-lease` and `local-path-storage`. ADR-006 keeps Docker Compose as the
everyday stack and uses a local Kubernetes cluster (k3d on Docker Desktop) for scaling tests. Any
work on such a cluster today means switching to a terminal and running `kubectl`.

The goal asks for "a first simple version" of the tab that "interface[s] with the docker
kubernetes cluster/installation". A read-only view, built like the existing Docker view, is the
smallest useful step. It lets you see what runs on the local cluster, whether it is healthy, and
what a pod logs, without leaving the cockpit.

## What Changes

- **The Kubernetes tab becomes a real view** in place of the placeholder. It is read-only, like
  the Docker view.
- **Cluster header.** It shows the kubeconfig context in use, and whether the cluster answers:
  server version and the number of ready nodes.
- **Context.** By default the tab uses the context `docker-desktop`. A selector lists the
  kubeconfig's contexts, so a k3d cluster (`k3d-…`, ADR-006) can be picked too. The choice is
  remembered in settings.
- **Namespace filter.** Choose "All namespaces" (the default) or one namespace from the cluster's
  list.
- **Three tables, one per sub-tab:**
  - **Pods:** name, namespace, status, ready/total containers, restarts, age, node. Restarts are
    highlighted when above zero, and pods that aren't running are highlighted.
  - **Deployments:** name, namespace, ready/desired, up-to-date, available, age.
  - **Services:** name, namespace, type, cluster IP, ports.
- **Pod logs.** Clicking a pod's name opens its last 200 log lines, from the first container or a
  chosen one, in a panel, as the Docker view does for containers.
- **Refresh and failures.** The view refreshes every 5 s while open. If the switch "Kubernetes
  Enabled" is off, it shows the same kind of disabled notice as Docker. If kubectl is missing or
  the cluster doesn't answer, it says so, with the reason, and the rest of the cockpit is
  unaffected.
- **The cockpit stays project-neutral.** Nothing is specific to the OMS.

## Scope

### In scope

- A main-process Kubernetes service and IPC channels: contexts, cluster status, namespaces, pods,
  deployments, services, pod logs. They return typed results rather than throwing, as
  `DockerService` does.
- The renderer view, its store and the navigation entry, replacing the placeholder.
- Reading the existing `kubernetesEnabled` switch, and remembering the chosen context in settings.
- Unit tests with a mocked cluster client or CLI, and the docs (cockpit README,
  `oms-knowledge-base/tools/developer-cockpit.md`).

### Out of scope

- **Any action that changes the cluster:** deleting pods, scaling, restarting, applying manifests,
  port-forwarding, exec. The first version is read-only.
- **Deploying the OMS to Kubernetes.** There are no manifests in the repository (CLAUDE.md), and
  that work belongs to ADR-006's scaling-test setup.
- **Live log streaming (`-f`), pod events, resource usage (metrics-server), and other resource
  kinds** (StatefulSets, Jobs, ConfigMaps, Ingress, CRDs such as CloudNativePG or Strimzi).
- **Enabling Kubernetes in Docker Desktop, or creating clusters.**

## Acceptance Criteria

- **AC-1** — Given "Kubernetes Enabled" is on and the context `docker-desktop` answers, when the
  Kubernetes tab opens, then the header shows the context name `docker-desktop`, the server version
  and "1/1 nodes ready". The Pods table lists every pod in all namespaces with name, namespace,
  status, ready (e.g. `1/1`), restarts, age and node.
- **AC-2** — Given the Pods table is shown, when the user picks namespace `kube-system` in the
  namespace filter, then only pods of `kube-system` are listed. When "All namespaces" is picked
  again, every pod is listed again.
- **AC-3** — Given a pod with restarts above zero, or a status other than Running/Succeeded (e.g.
  `Pending`, `CrashLoopBackOff`), when the Pods table is shown, then that row's restarts cell or
  status cell is visibly highlighted, and rows of healthy running pods are not.
- **AC-4** — Given the Deployments sub-tab is selected, when the cluster has deployments (e.g.
  `kube-system/coredns`), then each is listed with name, namespace, ready/desired (e.g. `2/2`),
  up-to-date, available and age. Given the Services sub-tab, each service is listed with name,
  namespace, type, cluster IP and ports (e.g. `53/UDP,53/TCP,9153/TCP`).
- **AC-5** — Given a pod in the Pods table, when the user clicks its name, then a log panel shows
  the last 200 lines of that pod's logs. A pod with several containers offers its containers to
  choose from, defaulting to the first. A failed log fetch shows the reason in the panel.
- **AC-6** — Given the kubeconfig has several contexts, when the user picks another one in the
  context selector, then the view reloads from that context, and the choice is still selected after
  the cockpit restarts. When no context has been chosen, `docker-desktop` is used if it exists,
  otherwise the kubeconfig's current context.
- **AC-7** — Given "Kubernetes Enabled" is off, when the tab opens, then it shows "Kubernetes is
  disabled. Enable it in Settings → Infrastructure." and makes no cluster call. Given kubectl is
  missing or the cluster doesn't answer within 10 s, it shows "Cluster not reachable" with the
  reason, keeps the last good data visible if there was any, and the app stays responsive.
- **AC-8** — Given the tab is open, when 5 s pass, then the selected sub-tab's data is fetched
  again, with no full reload and no lost selection. When the tab is left, the refresh stops.

## Impact

| Area | Impact |
|---|---|
| Modules | developer-cockpit (new Kubernetes service, IPC and preload, shared types, store, view, navigation/ContentArea, settings type, tests, README); oms-knowledge-base (cockpit tool page) |
| Contracts (OpenAPI / Avro) | none |
| Data (tables, migrations) | none. One optional setting is added to the cockpit's local settings file (the chosen context). |
| Events / Kafka topics | none |
| Consumers (oms-ui, downstream) | none |
| Knowledge base | `oms-knowledge-base/tools/developer-cockpit.md`: new Kubernetes section |

## Open Questions

- [resolved] Read-only, or with actions such as delete pod and scale? → assumption: read-only for
  this first version, as the Docker view is. Actions change the cluster, need confirmations, and
  are a follow-up.
- [resolved] Docker Desktop only, or any cluster? → assumption: any kubeconfig context, defaulting
  to `docker-desktop`. This also covers ADR-006's k3d cluster at no extra cost.
- [resolved] Which resources? → assumption: Pods (with logs), Deployments and Services, as in the
  cockpit's own design (`spec/03-features.md` §12). Everything else is deferred.
- [resolved] Refresh interval? → assumption: 5 s, the Docker view's default. Not configurable in
  this version.
- [resolved] Talk to the cluster through the `kubectl` CLI or the `@kubernetes/client-node`
  library? → assumption: decided in the design. It is an implementation choice and doesn't change
  the ACs.
