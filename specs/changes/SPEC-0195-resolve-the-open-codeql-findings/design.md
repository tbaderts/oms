# Design — SPEC-0195: Resolve the open CodeQL findings

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

- `tools/docs-check/docs-check.mjs`, `svgProblems(text)`: four `replace` calls remove processing
  instructions, comments, CDATA sections and the DOCTYPE, one kind after the other, before the tags are
  read. Because comments go first, a comment start that is only text in a CDATA section starts a "comment".
  Further down, `/@media[^{]*prefers-color-scheme\s*:\s*dark/i` looks for dark-mode styles.
- `tools/okf-check/okf-check.mjs`, `insertEntries`: `m[1].replace(/[#?].*$/, '')` cuts the fragment or query
  off a link target.
- `specs/tools/reviewer-eval.mjs`: `SECTION` starts with `(?:[#*]+\s*)*`, a repeated group in a repetition.
- `.github/workflows/spec-gates.yml` has no `permissions`; the other three workflows set them.
  `specs/tools/ci-workflow.test.mjs` already tests rules on the workflows and is the pattern to follow.
- `oms-core` `SecurityConfig#apiSecurity` turns CSRF protection off, is stateless and accepts only bearer
  tokens. `SecurityConfigWebTest` runs this filter chain without a database or Kafka.
- `oms-streaming-service` `RSocketSecurityConfig#httpUnchanged` turns it off for the HTTP port.
  `ActuatorEndpointsTest` starts the service without Kafka on a random port, and is the example for the new
  test. The dev profile adds `TestStreamController`.
- Read: `delivery/ci-cd.md`, `specs/project.md`, the policies.

## Approach

| Alert | File | Change |
|---|---|---|
| 1 | `spec-gates.yml` | Top-level `permissions: contents: read`, as in `build.yml`. The job only checks out and reads |
| 2, 8 | `docs-check.mjs` | New function `elementsAndText(text)`: one pass from left to right. At each `<` it looks which of a processing instruction, a comment, a CDATA section or a DOCTYPE (any case) starts there, and skips to that kind's end with `indexOf`. What starts first wins, as in XML. When the end is missing, the rest of the text is kept, so its `<` makes the file "not well-formed", as today |
| 3 | `docs-check.mjs` | New function `hasDarkStyles(text)`: splits at `{`, and in each part looks for `prefers-color-scheme: dark` after the first `@media`. It accepts exactly what the pattern accepts |
| 4 | `okf-check.mjs` | `m[1].split(/[#?]/, 1)[0]` |
| 5 | `reviewer-eval.mjs` | `SECTION` starts with `(?:[#*][#*\s]*)?`: the same texts match, with one way to match each |
| 11 | `SecurityConfig.java` | A comment above `csrf.disable()` with the reason, naming the test |
| 12, 13 | `RSocketSecurityConfig.java` | The same |
| 6, 7, 9 to 13 | GitHub | `gh api -X PATCH repos/{owner}/{repo}/code-scanning/alerts/<n>` with `state=dismissed`, the reason (`used in tests` for 6, 7 and 9, `false positive` for 10 to 13) and a comment of at most 280 characters from the proposal's table |

No runtime code of a service changes, only comments.

## Contract Changes

None — no API or schema is touched.

## Data & Persistence

None — nothing is stored.

## Events & Messaging

None — no event or topic is touched.

## Domain, State & Orchestration

None — no order behaviour is touched.

## Alternatives & Decisions

- **One pass instead of a fixed order of `replace` calls.** Removing CDATA first would only turn the problem
  round: a `<![CDATA[` inside a comment would then hide content. An XML parser would be a new dependency for
  a check that only needs the tags.
- **`indexOf` instead of one combined pattern.** A pattern with an open end is slow again when the end is
  missing, and CodeQL would report it again.
- **An unclosed comment keeps all the text after it.** Today, later comments are still removed. Both ways the
  file is reported as not well-formed; at most a second message about the same file differs.
- **Alerts 6, 7, 9 and 10 are dismissed, not fixed,** as approved with the proposal.
- **The tests for alerts 11 to 13 test the reason,** not the setting: a request with only a cookie is refused,
  and no HTTP endpoint accepts a write. They stay valid if CSRF protection is ever turned on.
- **Dismissals come after these tests pass,** in one task.
- No new dependency and no build change.
- **Changed during implementation: alert 4 is not reachable.** The pattern is slow only when a line break
  follows the `#` characters, and `ENTRY` never captures one. The proposal's 3.4 s were measured on a text with
  a line break. The one-line change stays, because it is simpler than a dismissal; the AC-3 test therefore
  passes before the change as well, and only holds the behaviour.
- **Changed during verification: the one pass also skips quoted attribute values, and docs-check refuses a
  DOCTYPE with an internal subset.** The code review showed that both could still hide a `<script>`. An internal
  subset can define attributes and content that a check of the tags cannot see; no SVG of the repository has
  one. An element name counts without its namespace prefix, so `<s:script>` is a script.

## Risks & Mitigations

- **A changed pattern accepts something else.** For alerts 3, 4 and 5 the tests compare the old and the new
  form on a set of samples, and the checks' output on the repository stays identical (AC-5).
- **`spec-gates` needs more than read access.** `spec.mjs ci` only runs git and reads files; `build.yml`
  checks out with the same permission. The workflow runs only on pull requests, so no push proves it.
- **Another session is changing `oms-core` (SPEC-0190) in this checkout,** so its tests may not compile for a
  while. This ticket's two oms-core files are not among its changes. The new test is run in a temporary git
  worktree of the last commit; the full `spec verify` waits until the module compiles again.
- **Time limits in tests can fail on a busy machine.** The limit is 2 seconds, and the fixed code needs
  milliseconds.
- **CodeQL may keep an alert open after the push.** Checked after the push; a follow-up commit fixes it.

## Test Strategy

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | unit | `tools/docs-check/test/docs-check.test.mjs`: "an SVG cannot hide content between CDATA sections (SPEC-0195 AC-1)" (new) | `contains <script>` is reported; the reverse case, a CDATA start inside a comment, too; both kinds alone still pass |
| AC-2 | unit | same file: "svg checks are fast on repeated markup (SPEC-0195 AC-2)" (new) | Each of the four texts ends within 2 s. A sample table shows that dark styles are found as before |
| AC-3 | unit | `tools/okf-check/test/fix-indexes.test.mjs`: "a link with a very long fragment (SPEC-0195 AC-3)" (new) | `planIndexFixes` and `applyIndexFixes` end within 2 s and the entry stands after the last document link |
| AC-4 | unit | `specs/tools/reviewer-eval.test.mjs`: "lines of # or * do not slow the scoring (SPEC-0195 AC-4)" (new) | `scoreCase` within 2 s, equal to the score without the lines; section headings in all known forms are still found |
| AC-5 | script | all existing tests of the four tools; docs-check and okf-check on the repository before and after | Tests pass; outputs are identical |
| AC-6 | unit | `specs/tools/ci-workflow.test.mjs`: "every workflow limits its token (SPEC-0195 AC-6)" (new) | `spec-gates.yml` has exactly `contents: read`; every workflow sets permissions at the top or in each job; a copy without them is reported |
| AC-7 | web-mvc | `SecurityConfigWebTest#aCookieIsNoLogin` (new) | POST with a `JSESSIONID` cookie and no token: 401, no `Set-Cookie`, no session created |
| AC-8 | web, whole service without Kafka, dev profile included | `HttpEndpointsReadOnlyTest` in `oms-streaming-service` (new) | Every mapping, actuator included, names only GET, HEAD or OPTIONS; the known paths are among them; a POST to each answers 4xx |
| AC-9 | script | `gh api …/code-scanning/alerts/<n>` for the 7 alerts | State `dismissed`, reason and comment set |

## Policy Compliance

<!-- For every policy in specs/policies/architecture-policies.md: Status is `comply`, `n/a` or
     `exception`. For comply, say *how* briefly. n/a and exception need a justification. Any
     exception forces human approval of this design. -->

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No contract is touched |
| P-02 | Specification before code, generated models only | n/a | No contract is touched |
| P-03 | Never edit generated code | comply | No generated file is edited |
| P-04 | Contracts evolve compatibly | n/a | No contract is touched |
| P-05 | Every state change is recorded in the event log | n/a | No state change is touched |
| P-06 | Kafka only through the transactional outbox | n/a | No messaging is touched |
| P-07 | Schema changes through new Liquibase changesets | n/a | No schema change |
| P-08 | Concurrency and idempotency are explicit | n/a | No concurrent code is touched |
| P-09 | Commands and queries stay separate | n/a | No endpoint is added or changed |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No transition is touched |
| P-11 | Layering and conventions | comply | Tests follow `SecurityConfigWebTest`, `ActuatorEndpointsTest` and the tools' existing test files |
| P-12 | Jackson 3 only | n/a | No JSON binding is added |
| P-13 | Errors and validation follow the framework specs | comply | Unchanged; AC-7 asserts the existing 401 answer |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Tests for AC-1 to AC-4 and AC-6 are written first and fail before the fix; AC-7 and AC-8 hold existing behaviour |
| P-15 | Observability | n/a | No new flow |
| P-16 | Security | comply | The workflow token is limited to reading; the reasons for running without CSRF protection are tested |
| P-17 | Simplicity and dependencies | comply | Small local changes, no dependency |
| P-18 | Modules build standalone | comply | `spec verify` checks the four modules |
| P-19 | Documentation follows behaviour | comply | `delivery/ci-cd.md`, see below |

## Knowledge Base Updates

- `delivery/ci-cd.md`: a short section on CodeQL: what it analyses, where its alerts are, that each is fixed or
  dismissed with a reason; and that `ci-workflow.test.mjs` fails for a workflow without `permissions`.
