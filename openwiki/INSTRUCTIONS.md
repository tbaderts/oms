# OpenWiki brief for the OMS

## Audience and scope

Readers are engineers joining the OMS and coding agents working in it. They know Java, Spring Boot,
Kafka and trading (FIX, order lifecycle), but not this codebase. Explain how things work and why
they are built that way. Leave out generic background on the technologies.

## Sources of truth

- **Code and tests** are authoritative for behaviour.
- **`oms-knowledge-base/`** is authoritative for intent: ADRs, specs, the domain model and the
  curated architecture views. When the wiki and the knowledge base disagree, follow the code and
  flag the gap. Do not silently pick one.
- **`oms-knowledge-base/architecture/context/c4-model.md`** holds the hand-maintained C4 system
  context and container diagrams. **Do not regenerate these levels.** Link to that page from
  `architecture/system-overview.md` and from every service page. The wiki's job is the levels below.

## Diagrams

Diagrams are a primary deliverable, not decoration. Use **Mermaid only**. Never draw ASCII-art
diagrams in `text` fences; convert any existing ones to Mermaid.

### Required diagrams

| Page | Diagram |
|---|---|
| `architecture/system-overview.md` | Replace the ASCII order flow with a `sequenceDiagram`. Link to the C4 page for context and containers. |
| each `services/*.md` and `oms-core/index.md` | A **component diagram**: a `flowchart LR` with one `subgraph` per layer (API / application / domain / persistence / messaging), showing the main classes or packages and the external containers they call. |
| `oms-core/command-processing.md` | A `sequenceDiagram` from REST and Kafka intake through `CommandDispatcher`, the task pipeline and the single transaction. |
| `oms-core/order-and-execution-flows.md` | A `stateDiagram-v2` for the market order and client order lifecycles, matching `oms-knowledge-base/domain/model/order-state.md`, plus a `sequenceDiagram` for partial fill, cancel and bust. |
| `oms-core/outbox-and-kafka-publishing.md` | A `sequenceDiagram` of transaction → outbox → `OutboxRelay` → topic, including failure and dead-letter paths. |
| `oms-core/event-log-and-versioning.md` | An `erDiagram` of `orders`, `order_events`, outbox, command log and projections, with keys and the version column. |
| `oms-core/persistence-and-archiving.md` | A `flowchart` of primary → publication `oms_history` → archive replica → `oms-query`, and `RetentionJob` deleting from the primary. |
| `integrations/*.md` | A producer → topic → consumer `flowchart` for every topic the page covers, including its DLT. |
| `services/streaming-service.md` | A `sequenceDiagram` of subscribe → snapshot → live updates → de-duplication. |

### Conventions

- **Label every edge** with protocol and payload, e.g. `REST /api/command/execute`,
  `Kafka oms_orders / OrderMessage (Avro)`, `RSocket orders.stream`, `JDBC`.
- **Name real things.** Use actual class, topic, table and endpoint names from the code, not generic
  ones like "Service" or "Database".
- **Keep diagrams focused.** Aim for 15 nodes or fewer. Split a large diagram into two before
  shrinking its labels.
- **Use the C4 page's colours** so the wiki and the knowledge base look like one set:
  ```
  classDef container fill:#438dd5,stroke:#2e6295,color:#fff
  classDef ext fill:#8a8a8a,stroke:#6b6b6b,color:#fff
  classDef planned fill:#8a8a8a,stroke:#6b6b6b,color:#fff,stroke-dasharray:5 5
  classDef topic fill:#f5a623,stroke:#b87a14,color:#000
  ```
- **Mark planned parts** (market adapter, booking consumer) with the `planned` class and dashed
  edges (`-.->`). Never draw them as built.
- **Every diagram gets one or two sentences** right after it, saying what to notice. Don't restate
  every arrow.
- **No HTML in labels except `<br/>` and `<b>`.** Quote labels that contain punctuation.

## Writing conventions

- Plain, direct English. Use present tense for what the code does.
- Cite SPEC and ADR numbers where a behaviour comes from one.
- Ports, topic names and environment variables must match `docker-compose.yml` and the services'
  `application.yml`.
