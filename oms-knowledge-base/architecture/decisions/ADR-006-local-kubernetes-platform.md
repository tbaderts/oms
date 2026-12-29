---
type: Decision
id: "ADR-006"
title: "Decision: Compose and a Lightweight Local Kubernetes Coexist; No Local Cozystack"
description: "Docker Compose stays the everyday local stack; scaling tests may use a disposable k3d cluster with upstream operators, one at a time. Cozystack is too large for a laptop and only a candidate for a shared environment."
decision: coexist
tags: [decision, infrastructure, kubernetes, cozystack, k3d, docker-compose, local-development]
aliases: [infrastructure/cozystack]
status: stable
updated: "2026-12-28T23:42:49Z"
generated: { by: claude-code/claude-opus-5-5, at: "2026-11-26T14:00:00Z" }
sources:
  - resource: https://cozystack.io/docs/install/hardware-requirements/
  - resource: https://cozystack.io/docs/applications/kafka/
  - resource: "repo:docker-compose.yml"
  - resource: "repo:specs/archive/SPEC-0078-evaluate-cozystack-for-local-kubernetes/spike/timings.md"
  - resource: "repo:specs/archive/SPEC-0078-evaluate-cozystack-for-local-kubernetes/spike/k3d-stats.txt"
---
# Decision: Compose and a Lightweight Local Kubernetes Coexist; No Local Cozystack

## Context

The OMS runs on one `docker-compose.yml` ([Local Docker Stack](../../infrastructure/local-docker-stack.md)).
Compose runs one container per service, so it does not show how the OMS scales. The question was whether
a local Kubernetes platform, Cozystack in particular, should replace it or stand beside it.

## Decision

- **Docker Compose stays the everyday stack.** It is lighter and faster to iterate on.
- **Scaling tests use a disposable k3d cluster** with the upstream operators: CloudNativePG for
  PostgreSQL, Strimzi for Kafka, the OT-Container-Kit redis-operator and grafana-operator.
- **One at a time.** Together they need about 14 of the 15.2 GiB that Docker had: 7.4 for k3d with 3
  oms-core, and an estimated 6.6 for all 17 compose services, Control Center and pgAdmin included.
- **Cozystack is not used locally.** Its smallest documented setup needs more than twice the memory of
  the laptop.

Nothing of the Kubernetes option is in the repository except the prototype scripts of the evaluation, in
`specs/archive/SPEC-0078-evaluate-cozystack-for-local-kubernetes/spike/`.

## Kubernetes options compared

Measured on 2026-11-26 on a Ryzen 7 6800H laptop with 31.2 GB, Windows 11 and Docker Desktop
(16 CPUs, 15.2 GiB).

| Option | Memory | Change one class until it serves | Scaling test | Fits the laptop |
|---|---|---|---|---|
| Compose | 5.4 GiB for the 15 everyday services | 30.8 s | no | yes |
| k3d with the operators | 4.0 GiB with idle instances; 7.4 GiB with 3 oms-core | 56.2 s with one replica | yes: 3 replicas over 3 nodes in 19 s | yes |
| Cozystack on 3 Talos VMs | 72 GB, the documented minimum | not measured | yes | no |
| Cozystack on one k3s host | not documented | not measured | yes | no: needs a Linux host of its own |

## Consequences

- oms-core ran unchanged on CloudNativePG and Strimzi, so manifests written for k3d carry over to
  Cozystack, which uses the same operators.
- The Schema Registry needs a Deployment of its own on every Kubernetes option.
- Recreate the k3d cluster instead of restarting it: after a restart Kafka came back only after about
  10.5 minutes; a new cluster took about 6.
- Keep about 30 GB of disk free. Each image import writes the whole image into every node.
- oms-core reports ready while Kafka is down ([ADR-005](ADR-005-transactional-outbox.md)), so readiness
  does not show that a cluster is usable.

## Cozystack for a shared environment

[Cozystack](https://cozystack.io/) turns machines into a small cloud on Kubernetes, with managed
PostgreSQL, Kafka and Redis from operators. It stays the candidate for a shared test or demo environment
on dedicated hardware: at least 3 hosts with 8 cores and 24 GB each. It brings no Schema Registry and its
own monitoring instead of the Grafana stack. Open: which environment comes first, how images are built and
published, and whether migrations and schema registration run as jobs.

## Not built yet

| ID | Work |
|---|---|
| F-1 | k3d manifests and scripts for scaling tests |
| F-2 | a layered oms-core image and a local registry, for a faster loop |
| F-3 | the Grafana stack on the cluster |
| F-4 | the archive replica on CloudNativePG |
| F-5 | a new evaluation of Cozystack for a shared environment |
