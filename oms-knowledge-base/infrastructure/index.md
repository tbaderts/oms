# Infrastructure

Where the OMS runs and how it is watched: the local Docker stack, and the Grafana stack with its dashboards, alerts and runbooks. Kubernetes and Cozystack are covered by [ADR-006](../architecture/decisions/ADR-006-local-kubernetes-platform.md).

Back to the [knowledge base index](../index.md).

## Documents

- [Local Docker Stack](local-docker-stack.md) — The root docker-compose.yml: every OMS service and its infrastructure with ports, how to start, rebuild and reset it, the development users and clients of Keycloak, host-native runs and the smoke tests.
- [Observability](observability.md) — How to watch the OMS: how services send traces, logs and metrics to the Grafana LGTM stack, useful queries, the dashboards, and every alert rule with its runbook.
