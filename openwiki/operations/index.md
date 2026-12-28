# Files

- [Local Stack and Configuration](local-stack-and-configuration.md) - How to run the OMS locally from the root docker-compose.yml or host-native with bootRun. Covers which images need a prebuilt jar, every service's ports, env files and volumes, sign-in, and the oms-core settings and feature flags (Kafka, tokens, replica, time limits, end of day, retention, partitions, OTLP).
- [Observability](observability.md) - How OMS services report traces, metrics and logs over OTLP to Grafana Alloy, which forwards them to Tempo, Mimir and Loki. Covers the provisioned Grafana dashboards and alert rules, the OMS business, SLA, outbox and dead-letter metrics, the scraped Kafka and Postgres metrics, log correlation fields, and the smoke tests.
