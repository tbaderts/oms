# Software Delivery

How the OMS is built and shipped: spec-driven development, testing, CI/CD, release and deploy, the team manifesto, skill profiles and AI-augmented development.

Back to the [knowledge base index](../index.md).

## Documents

- [AI-Augmented Development](ai-augmented-development.md) — How AI agents are used in OMS development: Claude Code driven by spec tickets, the knowledge and grafana MCP servers, the skills, hooks and reviewer agent, which file configures what, and the practices that keep the results right.
- [Continuous Integration and Delivery](ci-cd.md) — What runs automatically when the OMS changes: the spec-gates and OpenWiki GitHub workflows, the per-module verify commands the spec gates run, and what does not exist yet (build and test CI, image publishing, deployment).
- [OMS Development Team Manifesto: Core Values & Principles](manifesto.md) — Core values and principles of the OMS development team.
- [Release and Deploy](release-and-deploy.md) — How the OMS is built and run today (locally, with the root docker-compose.yml, images built from each module's Dockerfile), how versions are handled, and what a release process would add; Kubernetes via Cozystack is planned.
- [Reviewer Eval](reviewer-eval.md) — How well the spec-reviewer agent finds known defects: the eval that seeds a defect into a finished ticket and scores the reviewer's report, how to run and read it, how to add a case, and the baseline of 2026-12-26.
- [OMS Team Skill Profiles](skill-profiles.md) — Skill profiles and general traits for building a well-rounded OMS team across the architecture pillars.
- [OMS Layered Architecture Framework](software-architecture-methodology.md) — Layered architecture framework with four pillars: execution, application, development and operations architecture.
- [Software Factory](software-factory.md) — The plan for running the OMS spec workflow with less and less supervision: the target picture, the rules that hold at every stage, the building blocks (full-stack evidence, branch and pull request per ticket, a runner script, an always-on host), the stages with their exit conditions, and the decisions made and still open.
- [Spec-Driven Development](spec-driven-development.md) — How a change goes from intent to verified result in the OMS: spec tickets with proposal, design, plan, implement and verify stages, gates run by specs/tools/spec.mjs, human approvals, autopilot, and where the developer cockpit fits.
- [Testing Patterns Specification](testing.md) — Testing conventions for the OMS: unit, integration and end-to-end tiers, fixtures and Testcontainers.
