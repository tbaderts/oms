# Software Delivery

How a change to the OMS is made, tested, built and shipped: spec-driven development with AI agents, testing, continuous integration and the plan for more autonomy.

Back to the [knowledge base index](../index.md).

## Documents

- [Spec-Driven Development](spec-driven-development.md) — How a change goes from intent to verified result in the OMS: spec tickets with proposal, design, plan, implement and verify stages, gates run by specs/tools/spec.mjs, human approvals, autopilot, and where the developer cockpit fits.
- [AI-Augmented Development](ai-augmented-development.md) — How AI agents are used in OMS development: Claude Code driven by spec tickets, the knowledge and grafana MCP servers, the skills, hooks and reviewer agent, which file configures what, and the practices that keep the results right.
- [Testing](testing.md) — How the OMS is tested: the unit and integration Gradle tasks, the tier guard, shared Testcontainers context worlds, waiting helpers, architecture tests, the event-log replay harness with golden fixtures, coverage, and the Vitest and Playwright suites of the user interfaces.
- [Continuous Integration and Delivery](ci-cd.md) — What runs automatically when the OMS changes and how it is built and deployed: the GitHub Actions workflows for build, spec gates and OpenWiki, the verify commands per module, Docker images, schema registration, versions, and what does not exist yet (image publishing, a deployment pipeline).
- [Reviewer Eval](reviewer-eval.md) — How well the spec-reviewer agent finds known defects: the eval that seeds a defect into a finished ticket and scores the reviewer's report, how to run and read it, how to add a case, and the baseline of 2026-12-26.
- [Software Factory](software-factory.md) — The plan for running the OMS spec workflow with less and less supervision: the target picture, what is built today, the rules that hold at every stage, the missing building blocks (full-stack evidence, a branch and pull request per ticket, a runner script, an always-on host), the stages with their exit conditions, and the decisions.
