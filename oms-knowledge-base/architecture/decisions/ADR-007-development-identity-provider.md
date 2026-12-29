---
type: Decision
id: "ADR-007"
title: "Decision: Keycloak as the Development Identity Provider; oms-core Validates JWTs Locally"
description: "The compose stack runs Keycloak with a committed realm export to issue tokens; oms-core and the streaming service validate each JWT locally against cached keys, configured only by issuer, key URI and audience."
decision: keycloak-and-local-jwt-validation
tags: [decision, security, authentication, oauth2, keycloak, jwt]
status: stable
updated: "2026-12-28T23:42:07Z"
generated: { by: claude-code/claude-opus-5-5, at: "2026-12-06T12:00:00Z" }
sources:
  - resource: "repo:docker-compose.yml"
  - resource: "repo:oms-core/keycloak/oms-realm.json"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/config/SecurityConfig.java"
  - resource: "repo:specs/archive/SPEC-0097-authenticate-the-command-and-query-apis/design.md"
---
# Decision: Keycloak as the Development Identity Provider; oms-core Validates JWTs Locally

## Context

- The command and query APIs were open, and a REST command recorded no principal.
- oms-core needs to know who calls it. The roles per command and the account entitlements build on that.
- The local stack must have real users (a trader signs in to oms-ui) and a confidential client for scripts and
  the load suite.

## Decision

- **Development identity provider: Keycloak 26**, the compose service `keycloak` on port 8180,
  importing realm `oms` from `oms-core/keycloak/oms-realm.json`. Secrets in the export are
  `${ENV:default}` placeholders with development defaults, like `GF_SECURITY_ADMIN_PASSWORD`.
- **oms-core is an OAuth2 resource server** (Spring Security), configured only by issuer URI, JWKS
  URI and audience (`OMS_AUTH_*`). It validates each JWT locally: signature against the issuer's
  keys, fetched once and cached without expiry (fetched again only for an unknown key id, at most
  twice in 30 s), issuer, audience `oms-core` and expiry. There is no switch that turns it off.
- **The principal** is the token's `preferred_username`, else `sub`. Service clients carry their
  client id as `preferred_username` (a hardcoded claim in the realm).
- **oms-ui** signs users in with OIDC authorization code and PKCE (`oidc-client-ts`).
- **oms-streaming-service** is a resource server too, configured like oms-core (`OMS_AUTH_*`). It
  validates the token of each stream request and reads the snapshot with it. It has no client and no
  token of its own.
- **Account entitlements** are the token's `oms_accounts` claim, `*` meaning every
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
- Every caller of the API needs a token: the UI, the scripts, the `.http` templates and the load suite.
- Tests need no Keycloak: they sign tokens with a local key (`TestJwtIssuer`).

Details: [Command API](../../domain/interfaces/command-api.md#authentication),
[Local Docker Stack](../../infrastructure/local-docker-stack.md#identity-provider).
