# Proposal — SPEC-0195: Resolve the open CodeQL findings

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

CodeQL was turned on for the public `oms` repository on 2026-12-30 and reports 13 open alerts, 11 high
and 2 medium. Nobody has assessed them, so a real new alert would be hard to see among them. Each was
read in the code for this proposal, and the slow patterns were measured:

| Alert | Where | Assessment | Result |
|---|---|---|---|
| 1 | `.github/workflows/spec-gates.yml:10` | Real: the job's token gets the repository's default permissions. `build.yml` already limits its token to reading | Fix |
| 2, 8 | `tools/docs-check/docs-check.mjs:127` | Real: comments are removed before CDATA sections, so an SVG with `<!--` in one CDATA section and `-->` in a later one hides a `<script>` between them, and the check passes it (reproduced). Also slow: 2.6 s for 80 KB of `<?` | Fix |
| 3 | `tools/docs-check/docs-check.mjs:175` | Slow: 47 s for 240 KB of `@media` | Fix |
| 4 | `tools/okf-check/okf-check.mjs:772` | Slow: 3.4 s for a link of 40,000 `#` | Fix |
| 5 | `specs/tools/reviewer-eval.mjs:296` | Real: the time doubles with each extra `#` or `*` (27 characters take 0.12 s, so about 40 take many minutes). The input is a language model's review, where a line of `*` or `#` is plausible | Fix |
| 6 | `tools/ci-status/ci-status.test.mjs:216` | Not a problem: a test writes a fake `gh` script from its own constant | Dismiss: used in tests |
| 7 | `tools/docs-check/test/repo.test.mjs:71` | Not a problem: the text comes from `license.packages` in our own configuration and holds no backslash | Dismiss: used in tests |
| 9 | `tools/docs-check/test/repo.test.mjs:120` | Not a problem: the result is only searched for the words "OMS Lab", never shown as HTML | Dismiss: used in tests |
| 10 | `specs/tools/spec.mjs:167` | Not a problem: the result is only searched by the gates and printed as text, never shown as HTML | Dismiss: false positive |
| 11 | `oms-core` `SecurityConfig.java:85` | Not a problem: the API accepts only a bearer token in a header, which a browser never adds by itself. No cookie, session, form login or basic login exists, so a forged request gets 401 | Dismiss: false positive |
| 12, 13 | `oms-streaming-service` `RSocketSecurityConfig.java:46,47` | Not a problem: the HTTP port has only GET endpoints that read (health, metrics, metadata), so there is nothing to forge. The streams use RSocket and need a token | Dismiss: false positive |

The slow patterns are a small risk, because the tools read files of our own repository. The fixes are
small too.

## What Changes

- `docs-check` reports a `<script>` or other forbidden content that is hidden between CDATA sections.
- `docs-check`, `okf-check` and `reviewer-eval` finish quickly on the inputs above. Their results on
  every other input stay the same.
- The `spec-gates` workflow gets a token that can only read the repository.
- Two new tests hold the reasons for dismissing alerts 11 to 13: they fail if `oms-core` starts to
  accept a cookie, or if the streaming service gets an HTTP endpoint that is not a GET.
- On GitHub, alerts 6, 7 and 9 to 13 are dismissed, each with its reason as a comment.
- Nothing changes for users or for the services at runtime.

## Scope

### In scope

- The fixes for alerts 1 to 5 and 8, with tests.
- Tests for the reasons behind alerts 11 to 13, and a comment at both places in the code.
- Dismissing the 7 alerts on GitHub. **Approving this proposal approves these 7 dismissals.** They can be
  reopened at any time.

### Out of scope

- **A login for the streaming service's HTTP port.** Metadata and metrics are readable without a token
  there. That is a documented decision of SPEC-0105, and not what CodeQL reports.
- **Turning CSRF protection on**, which would add nothing to an API that uses only bearer tokens.
- **Changing `spec.mjs`:** developer-cockpit and knowledge-server hold copies of it that must stay equal.
- **Other CodeQL settings**, and alerts that appear after 2026-12-30.
- **developer-cockpit and knowledge-server.**

## Acceptance Criteria

- **AC-1** — Given an SVG with a `<script>` between a CDATA section that contains `<!--` and a later one
  that contains `-->`, when docs-check checks it, then it reports `contains <script>`.
- **AC-2** — Given SVG texts of 100,000 repetitions each of `<?`, `<!--`, `<![CDATA[` and `@media`, when
  docs-check checks each, then each check ends within 2 seconds.
- **AC-3** — Given an index page with a link whose target has 100,000 `#` characters, when okf-check adds a
  missing entry to that page, then it ends within 2 seconds and adds the entry at the right place.
- **AC-4** — Given a review output with a line of 10,000 `#` and one of 10,000 `*`, when reviewer-eval
  scores it, then it ends within 2 seconds, and the score equals that of the same output without these lines.
- **AC-5** — Given the repository's current files, when docs-check and okf-check run before and after the
  change, then their output is the same, and all existing tests of the changed tools pass.
- **AC-6** — Given the `spec-gates` workflow, when its permissions are read, then its token has
  `contents: read` and nothing else; a test fails when a workflow in the repository sets no permissions.
- **AC-7** — Given a POST to an `oms-core` command endpoint with a session cookie and no bearer token, when
  it is sent, then the answer is 401 and sets no cookie.
- **AC-8** — Given the running streaming service, when its HTTP endpoints are listed, actuator included,
  then every one accepts only read methods (GET, HEAD, OPTIONS); a POST to each path does not succeed.
- **AC-9** — Given the CodeQL alerts 6, 7, 9, 10, 11, 12 and 13, when they are read from GitHub, then each is
  dismissed, with the reason from the table above as its comment.

GitHub closes alerts 1 to 5 and 8 by itself when CodeQL analyses the pushed commit. That is checked after the
push and reported; it cannot be evidence for the gate, which comes before the push. If one stays open, it is
fixed in a follow-up commit of this ticket.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-core and oms-streaming-service (a test and a comment each), oms-knowledge-base (docs-check, okf-check, one page), spec-tooling (reviewer-eval, workflow and its test) |
| Contracts (OpenAPI / Avro) | None |
| Data (tables, migrations) | None |
| Events / Kafka topics | None |
| Consumers (oms-ui, downstream) | None |
| Knowledge base | `delivery/ci-cd.md`: CodeQL and where its alerts are handled; the token rule for workflows |

## Open Questions

- [resolved] Fix or dismiss alerts 6, 7 and 9, which are in test code? → assumption: dismiss. A change would
  only satisfy the tool.
- [resolved] Fix or dismiss alert 10? → assumption: dismiss. The result never becomes HTML, and a change would
  have to be copied into two other repositories.
- [resolved] When are the alerts dismissed? → assumption: during implementation, after the tests for AC-7 and
  AC-8 pass, because those tests are the evidence for the reasons.
