---
type: Requirement
title: "Backup and disaster recovery"
description: "After the loss of the primary database the OMS is restored within an agreed time, and no more than an agreed amount of data is missing."
tags: [non-functional, availability, backup, disaster-recovery]
status: draft
updated: "2026-12-28T22:47:40Z"
id: "NFR-029"
priority: "must"
implementation: "not-implemented"
capability: "/capabilities/retention-and-archive.md"
category: "availability"
metric: "Recovery point (data lost) and recovery time"
target: "No target agreed"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T22:47:40Z" }
sources:
  - resource: "repo:docker-compose.yml"
---
# NFR-029 Backup and disaster recovery

After the loss of the primary database the OMS is restored within an agreed time, and no more than an agreed amount of data is missing.

| Category | Metric | Target |
|---|---|---|
| availability | Recovery point (data lost) and recovery time | No target agreed |

## What exists today

It is not built. The repository holds no backup job, no restore procedure and no restore test.

The archive replica is not a backup. It holds only the history tables, a wrong update on the primary reaches it too, and
nobody has defined how to make a primary from it.

## Known gaps

- Recovery point and recovery time have to be agreed first. That is a product decision.
- The replica holds the only copy of archived orders, so it needs a backup as well.

Capability: [History Retention and Archive](../retention-and-archive.md).
