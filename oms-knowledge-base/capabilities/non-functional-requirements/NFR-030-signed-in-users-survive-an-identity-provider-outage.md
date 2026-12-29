---
type: Requirement
title: "Signed-in users survive an identity provider outage"
description: "oms-core goes on accepting valid tokens while the identity provider is down, once it has read the signing keys."
tags: [non-functional, availability, authentication, jwt]
status: stable
updated: "2026-12-28T23:31:22Z"
id: "NFR-030"
priority: "should"
implementation: "implemented"
capability: "/capabilities/access-control.md"
category: "availability"
metric: "Valid tokens that oms-core refuses while the provider is down, after its keys were read"
target: "0"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T22:47:40Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/config/SecurityConfig.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/config/JwtDecoderCachingTest.java"
---
# NFR-030 Signed-in users survive an identity provider outage

oms-core goes on accepting valid tokens while the identity provider is down, once it has read the signing keys.

| Category | Metric | Target |
|---|---|---|
| availability | Valid tokens that oms-core refuses while the provider is down, after its keys were read | 0 |

## How it is met

The decoder in `SecurityConfig` checks tokens locally. It reads the signing keys once, at the first token, and keeps them
without expiry. A token with an unknown key makes it read them again, at most twice
in 30 s.

## How it is verified

`JwtDecoderCachingTest#cachedKeysServeTokensWhileTheIssuerIsDown`: the keys are read once, and a new token is accepted
after the issuer has stopped.

## Known gaps

- Nobody can sign in or renew a token during the outage, so a user works on only until the token expires. The browser
  ends the session about a minute earlier, when the renewal fails (`AuthService`, `addSilentRenewError`).
- An instance that starts during the outage has no keys and answers 401.
- A key that the provider withdraws stays valid in oms-core until a restart or the next read of the keys.
- No test covers an outage for the streaming service, which has a decoder of its own.

Capability: [Access Control and Entitlements](../access-control.md).
