---
id: SPEC-0150
title: Refuse over-long command strings before the database
type: fix
status: proposal
awaiting:
autopilot: false
modules: [oms-contracts, oms-core, oms-kafka-errors, oms-knowledge-base]
approvals: []
owner: Toni Badertscher
created: 2026-12-17
blocked_from:
blocked_reason:
---

# SPEC-0150 — Refuse over-long command strings before the database

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

A command whose string values are longer than their columns must be refused at the boundary, not fail in the database. Today the command API and the Avro commands put no upper length on sessionId, clOrdId, text, execId, lastMkt and other strings, while their columns are VARCHAR(255) or shorter. Since SPEC-0134 such a value is a fault: REST answers 500 where 400 is right, and on Kafka the record is retried for the whole retry window (two minutes) and holds its partition before it is dead-lettered. Give every command string a maximum length in the contract and refuse a longer value with a validation error on both entry paths (REST 400, Kafka refused and acknowledged). Decide whether a database data exception (SQLState class 22) should also be dead-lettered at once by the error policy, as a net for whatever validation misses. Found by the independent review of SPEC-0134 (finding 1, 2026-12-17).

## Log

- 2026-12-17 created
