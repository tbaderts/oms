---
id: SPEC-0094
title: Store order notices in a structured jsonb field
type: feature
status: done
awaiting:
autopilot: false
modules: [oms-contracts, oms-core, oms-streaming-service, oms-ui, oms-knowledge-base]
approvals: [proposal]
owner: Toni Badertscher
created: 2026-12-04
blocked_from:
blocked_reason:
---

# SPEC-0094 — Store order notices in a structured jsonb field

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

the expire resaon should probably not got to text, as this is where customer instructions or instruction to the broker usually go. there can be a lot of things that write error text or warning that we might have to store with the order. so maybe it's better to have a more flexible structure with jsonb field that could store a variety of thing within an json structure that has the text, severity and some type if needed

## Log

- 2026-12-04 created
- 2026-12-04 06:16 — Origin: SPEC-0093 verify, reviewer finding 1. Expiry reasons (and other system errors/warnings) must not go to order.text, which holds client/broker instructions. Also in scope: refresh stale OpenAPI descriptions (oms-query-api.yml expireTime still names gtc-max-days; oms-cmd-api.yml should say GOOD_TILL_CANCEL is refused) - SPEC-0093 reviewer finding 2.
- 2026-12-04 06:54 — autopilot on
- 2026-12-04 06:56 — proposal gate passed; awaiting human approval
- 2026-12-04 07:26 — proposal approved by Toni Badertscher
- 2026-12-04 07:26 — proposal → design
- 2026-12-04 07:30 — design → plan
- 2026-12-04 07:30 — blocked: Design ready for review (design.md): jsonb column orders.notices (changeset 026) holding a List<OrderNotice(type, severity, text, time)>; written from LifecycleAction metadata in ApplyLifecycleActionTask (REJECT->VENUE_REJECT/ERROR, CANCEL_REJECT and REPLACE_REJECT->WARNING, EXPIRE->EXPIRY/INFO, default text when the reason is blank) and in PendingRequestResolver; new Avro OrderNotice + NoticeSeverity and OrderMessage.notices (optional, default null); query OrderDto.notices; no event schema version bump (additive). oms-ui: Notices detail section + column with the latest text. Unblock to continue with the plan.
- 2026-12-04 07:31 — unblocked → plan
- 2026-12-04 07:32 — plan → implement
- 2026-12-04 08:10 — verify run: pass
- 2026-12-04 08:11 — implement → verify
- 2026-12-04 08:34 — verify run: pass
- 2026-12-04 08:34 — verify → done
- 2026-12-04 08:34 — autopilot off
- 2026-12-04 13:29 — archived
