# Proposal — SPEC-0106: Replace command switches with one registry

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

The ticket goal: declare each command type once, with its Avro mapping, its order id and its
processor, and close review findings C-3 and C-7 (review 2026-12-04, ticket 12).

Today, oms-core lists its 15 command types by hand in at least five places, and they have to agree:

- `CommandListener.toCommand` is a 15-case `switch` that maps each Avro record
  (`org.example.common.model.msg.*Cmd`) to its command-API model and copies in the header.
- `CommandDispatcher.route` is an `if`/`instanceof` chain that picks the processor. Two of its
  branches call static `supports()` lists in `OrderLifecycleCommandProcessor` (9 types) and
  `ExecutionLifecycleCommandProcessor` (3 types).
- `CommandDispatcher.orderIdOf` is a 14-case `switch` that finds the order id for the
  `command_log` row. `ExecutionLifecycleCommandProcessor.orderIdOf` is a second copy for 3 of those
  types.
- `CommandController.executeCommand` picks the refusal's problem type with `instanceof OrderPlaceCmd`
  and `ExecutionLifecycleCommandProcessor.supports(command)`.

About half of these branches spell out fully qualified class names inline
(`org.example.common.model.cmd.OrderReplaceRequestCmd`,
`org.example.oms.service.place.OrderPlaceCommandProcessor`, …), because the same simple names exist
in both the `cmd` and `msg` packages.

This costs us in three ways:

- **A new command type needs edits in five places.** Nothing fails if one is missed. A type missing
  from `orderIdOf` silently logs a `null` order id. A type missing from `toCommand` dead-letters every
  Kafka delivery. A type missing from `route` answers 501 over REST.
- **The routing code is hard to review.** Nobody can see in one place which commands exist, which
  processor handles each, and how each is mapped.
- **Later tickets need the same per-type facts.** SPEC-0098 (client vs venue commands by role) needs a
  per-type attribute. Without a registry it would add a sixth hand-written list.

If we do nothing, every new command type (quotes, SPEC-0098's role split) makes all five lists
longer, and they keep drifting apart.

Related knowledge-base pages: `architecture/patterns/kafka-messaging.md` (decode, dispatch),
`architecture/patterns/transaction-handling.md` (dispatch in one transaction),
`capabilities/functional-requirements/FR-049-log-every-command.md` (command log),
`capabilities/non-functional-requirements/NFR-005-dead-letter-failed-commands.md`.

## What Changes

- oms-core gets one **command registry**. It has exactly one entry for each command type it handles.
  Each entry declares:
  - the command-API model class;
  - the Avro record class, and how to map the record to the model;
  - how to read the order id the command addresses;
  - the processor that handles it, and how its result becomes a `CommandDispatch`;
  - the problem type its REST refusal carries.
- These classes ask the registry and no longer list command types themselves: `CommandListener`
  (Avro → model), `CommandDispatcher` (routing and order id) and `CommandController` (refusal problem
  type).
- The static `supports()` and `orderIdOf()` lists in the two lifecycle processors go away. So do the
  inline fully qualified class names in the listener, dispatcher and controller.
- No behaviour changes for any caller:
  - HTTP status codes, response bodies and problem types are unchanged;
  - `command_log` rows, `order_events` and outbox messages are unchanged;
  - the `oms.commands.consumed{type,outcome}` counter and its dead-letter behaviour are unchanged.
- No **BREAKING** changes. No contract, schema or topic changes.

## Scope

### In scope

- The registry and one entry for each of the 15 command types in the `oms-cmd-api` discriminator
  mapping. Each has a matching Avro record in `oms-contracts/src/main/avro/`.
- Rewriting `CommandListener.toCommand`, `CommandDispatcher.route`, `CommandDispatcher.orderIdOf` and
  the per-type refusal mapping in `CommandController.executeCommand` on top of the registry.
- Removing `OrderLifecycleCommandProcessor.supports`, `ExecutionLifecycleCommandProcessor.supports` and
  `ExecutionLifecycleCommandProcessor.orderIdOf`. Removing the inline fully qualified class names in
  the three entry classes.
- A completeness test that fails when a generated command type has no entry.
- A startup check that fails when one type has two entries.
- Updating the knowledge-base pages that describe routing (see Impact).

### Out of scope

- **Processor-internal switches.** `OrderLifecycleCommandProcessor.process` (command →
  `LifecycleAction`) and `ExecutionLifecycleCommandProcessor.process` (command → action, exec id) are
  left as they are. They choose behaviour inside one processor, not routing between processors.
- **Pipeline task order** and the copied result classes: SPEC-0108.
- **The Kafka error policy** (retry, back-off, dead-letter routing): SPEC-0107. This ticket keeps the
  listener's "throw so it reaches the DLT" contract exactly as it is after SPEC-0107.
- **Roles and authorization per command type:**
  - client vs venue commands: SPEC-0098;
  - authentication: SPEC-0097.

  The registry entry is where SPEC-0098 may later add a role, but this ticket adds no role attribute.
- **Architecture tests (ArchUnit) for the "no type switches" rule:** SPEC-0109. This ticket proves it
  with its own test (AC-7), and SPEC-0109 may turn that into an ArchUnit rule.
- **Handlers for `QuoteCreateCmd` and `QuoteRequestCreateCmd`.** They stay unregistered and keep
  dead-lettering over Kafka.
- Any change to the OpenAPI or Avro contracts, to `CommandDecoder`, to `CommandOrigin`/`CommandContext`
  or to the scheduled jobs that dispatch commands. The jobs call `CommandDispatcher.dispatch`
  unchanged.

## Acceptance Criteria

- **AC-1** — Given an Avro record with a populated `CommandHeader`, for each of the 15 registered
  command types, when `CommandListener` consumes it, then:
  - `CommandDispatcher.dispatch` receives a command-API model of the matching type, with the same
    field values and header ids (`commandId`, `correlationId`, …) as before this change;
  - `oms.commands.consumed` is incremented with `type=<simple class name>` and the outcome
    (`applied` / `refused`).

  The existing `CommandListenerTest` cases pass unchanged, plus a parameterised case over all 15
  types.
- **AC-2** — Given a command of each of the 15 registered types, when it is dispatched over REST or
  Kafka, then it is routed to the same processor as before, and the observable outcome is unchanged:
  - HTTP status (201 for order create, execution create and place; 200 otherwise);
  - for a refusal: 400 `urn:oms:error:placement-refused` for `OrderPlaceCmd`, 400
    `urn:oms:error:execution-refused` for bust/whack/correct, 404 for an unknown client order on
    placement, 409 for a duplicate, and a 400 `CommandResult` FAILED for the rest;
  - the `command_log` row (outcome, order id, event version).

  The existing `CommandDispatcherTest`, `CommandControllerWebMvcTest` and command integration tests
  pass without changes to their assertions.
- **AC-3** — Given a command of each registered type that names an order, when its processor throws,
  then the `command_log` FAILED row carries that order id. For `ExecutionCreateCmd` the id comes from
  `execution.orderId`. `OrderCreateCmd` has no order id yet, so its row carries `null`. This is the
  same result as today's `orderIdOf`.
- **AC-4** — Given the generated models, when the registry completeness test runs, then it passes only
  if every entry has both a model class and an Avro class, and each type has exactly one entry,
  checked in both directions:
  - every subtype in the `oms-cmd-api` `Command` discriminator mapping has an entry;
  - every Avro record in `org.example.common.model.msg` whose `header` field is a `CommandHeader` has
    an entry, except the explicitly listed unhandled `QuoteCreateCmd` and `QuoteRequestCreateCmd`.

  A type added to the contracts without an entry fails the test with a message naming that type.
- **AC-5** — Given two registry entries for the same command type, when the oms-core application
  context starts, then startup fails with an error that names the duplicated type.
- **AC-6** — Given a command type with no registry entry, when it arrives over Kafka or is dispatched,
  then nothing is processed and the outcome is the same as today:
  - Kafka (for example a `QuoteCreateCmd` record): the listener throws, nothing is dispatched,
    `oms.commands.consumed{type=QuoteCreateCmd,outcome=failed}` is incremented, and the record reaches
    the dead-letter topic with its original bytes;
  - REST/dispatch: the result is `Unsupported`, the response is 501 "Command type not yet
    implemented", and a REFUSED `command_log` row is written.
- **AC-7** — Given the oms-core main sources, when the structural test runs, then:
  - `CommandListener`, `CommandDispatcher` and `CommandController` contain no `switch` case or
    `instanceof` test on a concrete command class and no fully qualified
    `org.example.common.model.*` or `org.example.oms.*` class name in code;
  - `supports(` and `orderIdOf(` no longer exist as static methods of the two lifecycle processors.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-core only |
| Contracts (OpenAPI / Avro) | none |
| Data (tables, migrations) | none |
| Events / Kafka topics | none. Same consumption, metrics and dead-letter behaviour on `commands` |
| Consumers (oms-ui, downstream) | none. REST responses and published messages are unchanged |
| Knowledge base | `architecture/patterns/kafka-messaging.md` (decode → registry → dispatch); `architecture/patterns/transaction-handling.md` (routing via the registry); a short "adding a command type" note where the command flow is described (`architecture/context/c4-model.md` or the kafka-messaging page). The generated `openwiki/` pages are regenerated, not hand-edited |

## Open Questions

- [resolved] What exactly do review findings C-3 and C-7 say? The 2026-12-04 review is not in
  the knowledge base. → assumption: as the ticket goal states them. C-3 is the hand-written type
  switches in `CommandListener`/`CommandDispatcher`; C-7 is the inline fully qualified class names.
  The ACs cover both.
- [resolved] Should the controller's per-type refusal mapping (`OrderPlaceCmd`, execution
  lifecycle) move into the registry too, although the goal names only the listener and dispatcher? →
  assumption: yes. Otherwise it keeps the last `supports()` caller and a sixth type list. The
  behaviour is unchanged (AC-2), so this is cheap to reverse.
- [resolved] What form does the registry take: an enum, a list of Spring beans, one
  `@Configuration` with a builder? → assumption: the design decides. The proposal fixes only "one
  declaration per type, checked for completeness (AC-4) and uniqueness (AC-5)".
- [resolved] Should the processor-internal command → action switches go into the registry? →
  assumption: no, they are out of scope. They don't route between processors, and moving them would
  widen a behaviour-neutral refactor into the processors.
- [resolved] How is the "no type switches" rule proven before SPEC-0109 adds ArchUnit? → assumption:
  by a plain JUnit test in oms-core (AC-7). SPEC-0109 may replace it with an ArchUnit rule.
- [resolved] Which sibling tickets come first? → assumption, from the planned order: SPEC-0107 is
  done first, so the listener's error handling may already sit in a shared module. This ticket
  changes only its mapping step. SPEC-0108 and SPEC-0098 come after it, and SPEC-0098 should add its
  per-type role to the registry entry rather than add a new list.
