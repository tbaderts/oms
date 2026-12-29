---
type: Requirement
title: "Authenticate every caller"
description: "A request or stream without a valid bearer token is refused before it reads or writes anything."
tags: [functional, security, login, token, authentication]
status: stable
updated: "2026-12-28T23:20:29Z"
id: "FR-060"
priority: "must"
implementation: "implemented"
capability: "/capabilities/access-control.md"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T23:02:11Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/config/SecurityConfig.java"
  - resource: "repo:oms-streaming-service/src/main/java/org/omslab/streaming/security/RSocketSecurityConfig.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/ApiAuthenticationIntegrationTest.java"
  - resource: "repo:oms-streaming-service/src/test/java/org/omslab/streaming/security/RSocketAuthenticationIntegrationTest.java"
---
# Authenticate every caller

A request or stream without a valid bearer token is refused before it reads or writes anything.

- **Given** a request or stream without a token, or with an invalid or expired one,
- **when** it reaches an oms-core API or a stream of the streaming service,
- **then** it is refused (`401`, or an RSocket error before any event) and nothing is written.

A token is checked for its signature, issuer, expiry and audience. Open without a token are health, info and the API documentation of oms-core, and the `health` route of the streaming service. What else answers without a token is in [NFR-012](../non-functional-requirements/NFR-012-every-api-needs-a-token.md#known-gaps).

Capability: [access-control](../access-control.md).
