---
type: Actor
title: "AI Agent"
description: "An AI assistant (Claude Code, Copilot, the cockpit assistant) that reads the knowledge base through MCP."
tags: [actor, system, mcp, assistant]
status: stable
updated: "2026-12-28T23:02:16Z"
kind: "system"
sources:
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/kb-server/src/main/java/io/kbserver/kb/KnowledgeBaseTools.java"
---
# AI Agent

An AI assistant (Claude Code, Copilot, the cockpit assistant) that reads the knowledge base through MCP.

## Responsibilities of the AI Agent

- Searches and reads the knowledge base.
- Drafts and implements spec tickets.
- Investigates a load run in Mission Control.

The knowledge server gives it no order data. For live orders it needs the
[Query API](../../domain/interfaces/query-api.md), like any other client.
