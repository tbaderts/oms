---
type: Decision
id: "ADR-007"
title: "Decision: Keycloak as the Development Identity Provider; oms-core Validates JWTs Locally"
description: "The compose stack runs Keycloak with a committed realm export to issue the tokens oms-core accepts; oms-core is an OAuth2 resource server configured only by issuer, JWKS URI and audience, validating JWTs against cached keys."
decision: keycloak-and-local-jwt-validation
tags: [decision, security, authentication, oauth2, keycloak, jwt]
status: draft
updated: "2026-12-06T15:00:00Z"
generated: { by: claude-code/claude-opus-5-5, at: "2026-12-06T12:00:00Z" }
sources:
  - resource: "repo:docker-compose.yml"
  - resource: "repo:oms-core/keycloak/oms-realm.json"
  - resource: "repo:oms-core/src/main/java/org/example/oms/config/SecurityConfig.java"
  - resource: "repo:specs/archive/SPEC-0097-authenticate-the-command-and-query-apis/design.md"
---
# Decision: Keycloak as the Development Identity Provider; oms-core Validates JWTs Locally

## Context

- Until SPEC-0097 the command and query APIs were open, and a REST command recorded no principal
  (review findings S-1 and S-2).
- oms-core needs to know who calls it; role separation (SPEC-0098) and account entitlements
  (SPEC-0105) build on that.
- The local stack must have real users (a trader signs in to oms-ui), a confidential client for
  oms-streaming-service (client credentials) and one for scripts and the load suite.

## Decision

- **Development identity provider: Keycloak 26**, the compose service `keycloak` on port 8180,
  importing realm `oms` from `oms-core/keycloak/oms-realm.json`. Secrets in the export are
  `${ENV:default}` placeholders with development defaults, like `GF_SECURITY_ADMIN_PASSWORD`.
- **oms-core is an OAuth2 resource server** (Spring Security), configured only by issuer URI, JWKS
  URI and audience (`OMS_AUTH_*`). It validates each JWT locally: signature against the issuer's
  keys, fetched once and cached without expiry (fetched again only for an unknown key id, at most
  every 30 s), issuer, audience `oms-core` and expiry. There is no switch that turns it off.
- **The principal** is the token's `preferred_username`, else `sub`. Service clients carry their
  client id as `preferred_username` (a hardcoded claim in the realm).
- **oms-ui** signs users in with OIDC authorization code and PKCE (`oidc-client-ts`).
- **oms-streaming-service** fetches a client-credentials token with a small hand-written provider,
  without Spring Security, so its own streams stay open until SPEC-0105.
  - *Amended by SPEC-0105:* oms-streaming-service is now a resource server itself, configured
    like oms-core (`OMS_AUTH_*`). It validates each subscriber's token on every stream request and
    reads the snapshot with that token; the provider, the filter and its Keycloak client were
    removed.
- **Account entitlements (SPEC-0105)** are the token's `oms_accounts` claim, `*` meaning every
  account. The realm sets it on users through group attributes and on service clients as a
  hardcoded `["*"]`.

## Alternatives rejected

- **Spring Authorization Server as an extra module:** users, a login page and refresh tokens would
  be code to own.
- **A mock OAuth2 server:** no real users or login form, so a trader's sign-in would be simulated.
- **Dex:** no client-credentials grant.
- **Opaque tokens with introspection:** a call to the identity provider per request.
- **`keycloak-js` in oms-ui:** provider-specific; `oidc-client-ts` works with any OIDC provider.

## Consequences

- Replacing Keycloak (for production, say) is configuration: issuer, JWKS URI, audience, and the
  UI's authority and client id.
- The compose stack has one more service; oms-core answers `401` until it is ready (20–30 s).
- Every caller of the API needs a token: the UI, the streaming service, the scripts, the `.http`
  templates and the load suite were changed with SPEC-0097. The developer cockpit's API Explorer
  needs its own change.
- Tests need no Keycloak: they sign tokens with a local key (`TestJwtIssuer`).

Details: [Command API](../../domain/interfaces/command-api.md#authentication),
[Local Docker Stack](../../infrastructure/local-docker-stack.md#identity-provider).
