---
type: Requirement
title: "Every API needs a token"
description: "An API answers only a caller with a valid bearer token; health, build information and the API documentation are the exceptions."
tags: [non-functional, security, authentication, oauth2, jwt]
status: stable
updated: "2026-12-28T23:36:31Z"
id: "NFR-012"
priority: "must"
implementation: "partial"
capability: "/capabilities/access-control.md"
category: "security"
metric: "APIs that answer without a valid token, other than health, info and API documentation"
target: "0"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T22:47:40Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/config/SecurityConfig.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/config/SecurityPropertiesGuard.java"
  - resource: "repo:oms-streaming-service/src/main/java/org/omslab/streaming/security/RSocketSecurityConfig.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/ApiAuthenticationIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/OperatorAccessIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/config/SecurityPropertiesGuardTest.java"
  - resource: "repo:oms-streaming-service/src/test/java/org/omslab/streaming/security/RSocketAuthenticationIntegrationTest.java"
---
# NFR-012 Every API needs a token

An API answers only a caller with a valid bearer token; health, build information and the API documentation are the exceptions.

| Category | Metric | Target |
|---|---|---|
| security | APIs that answer without a valid token, other than health, info and API documentation | 0 |

## How it is met

- **oms-core and the query service.** `SecurityConfig` requires a token for every path that is not in its list of open
  paths. A token needs a valid signature, issuer, audience and expiry; otherwise the answer is 401. Operator paths also
  need the role `oms-ops`.
- **Streams.** `RSocketSecurityConfig` requires a token on each request to `orders.stream` and `executions.stream`.
- **No start without settings.** `SecurityPropertiesGuard` refuses to start oms-core without issuer, key address or audience.

## How it is verified

- `ApiAuthenticationIntegrationTest`: no token, or an expired, foreign or tampered one, gets 401 and writes nothing.
- `OperatorAccessIntegrationTest`: operator paths, and what stays open.
- `RSocketAuthenticationIntegrationTest`: both streams reject a missing, foreign or expired token.
- `SecurityPropertiesGuardTest`: the refused start.

## Known gaps

These APIs answer without a token, which is why the requirement is partial. None of them serves the OMS's orders or executions:
- the price service's market data API, and oms-ui, which forwards to it and serves its settings at `/api/config`;
- the streaming service's HTTP port: blotter metadata, status and the actuator, and `/api/test/*` in the profile `dev`;
- Mission Control's `/mc/*`, which starts and stops load runs and shows their test orders. It listens on
  127.0.0.1 only;
- the actuators of the exchange simulator, the price service and oms-ui.

Commands over Kafka are a separate gap: [NFR-014](NFR-014-kafka-commands-are-authenticated.md).

Capability: [Access Control and Entitlements](../access-control.md).
