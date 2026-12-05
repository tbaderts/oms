# Tasks — SPEC-0102: Make order validation rule-based and complete

> **Stage 3 of 3 — the executable plan.** The implement stage works top to bottom and ticks each
> box only when its `verify:` check passes. Keep tasks small (one focused change, about one
> red→green cycle) and in dependency order:
>
> 1. Contracts (oms-contracts) and regeneration
> 2. Migration (new Liquibase changelog)
> 3. Behaviour, one task per AC or slice: write the failing test, implement, make it green
> 4. Wiring: API, messaging, configuration
> 5. Observability (logs, metrics)
> 6. Knowledge base and docs
> 7. Full verification (`spec verify`)
>
> Format, which the gate parses:
>
> ```
> - [ ] **T-1** Imperative summary (AC-1, AC-2)
>   - files: path/one.java, path/two.yaml
>   - verify: `./gradlew test --tests 'org.example.oms…SomeTest'` passes
> ```
>
> Every AC must be covered by at least one task, and every task needs a `verify:` line. Tasks may
> be added during implementation; record why under Notes.

## Tasks

Commands: `UT <Class>` = `cd oms-core && ./gradlew test --tests '<fully.qualified.Class>'`;
`IT <Class>` = `cd oms-core && ./gradlew integrationTest --tests '<fully.qualified.Class>'`.
Packages: rules `org.example.oms.service.command.validation`, entities `org.example.oms.model`,
repositories `org.example.oms.repository`, service `org.example.oms.service`.
`NNN` = the next free Liquibase changelog number at implementation time (027 if nothing else lands first).

### Reference data: inventory, schema and seed

- [x] **T-1** Re-run the symbol/account inventory and fix the seed lists (AC-5)
  - files: specs/changes/SPEC-0102-make-order-validation-rule-based-and-com/tasks.md (Notes: inventory result)
  - action: grep `oms-core/src/test`, `oms-core/scripts`, `tools/`, `mission-control/src`, `oms-ui/frontend/src`, `oms-exchange-simulator/src`, `oms-price-service/src` and `*.ipynb` for account literals (`account`, `ACC-`, `"A1"`, `-account`) and symbol literals (`symbol`). Start from the design's lists (33 instruments; accounts in Data & Persistence) **minus `ACC-E2E`** (see Notes). They must contain at least `load-account`, `ACC-PERF`, `ACC-SMOKE`, `ACC-EXP`, `ACC-1`, `A1` and `AAPL`, `INTC`, `BTCUSD`; add every further literal found (values added by SPEC-0106…0111 included). `ZZZZ`, `ZZZI`, `ACC-NOPE`, `ACC-INACTIVE` and per-run random accounts (`ACC-QA-<run>` …) stay out. Record the final lists under Notes.
  - verify: Notes list the final instrument and account sets and the grep commands used; every account and symbol literal those greps return is in the lists or named there as a deliberate exclusion
- [x] **T-2** Write the failing seed test `ReferenceDataSeedTest#seedCoversScriptsAndClients` (AC-5)
  - files: oms-core/src/test/java/org/example/oms/model/ReferenceDataSeedTest.java
  - action: parse the two seed CSVs from the classpath (`db/changelog/data/NNN-instruments.csv`, `NNN-accounts.csv`); assert they contain ACC-SMOKE, ACC-PERF, ACC-EXP, ACC-1, A1, load-account, replay-account, mc-account, account-01…account-10, AAPL, MSFT, IBM, NVDA, INTC, BTCUSD and the notebook symbols; assert they do not contain ZZZZ or ACC-E2E; every row `active=true`
  - verify: `UT org.example.oms.model.ReferenceDataSeedTest` fails (CSV files missing)
- [x] **T-3** Add changelog `NNN-reference-data.yaml` with the `instrument` and `account` tables and seed CSVs, included last in the master (AC-3, AC-4, AC-5)
  - files: oms-core/src/main/resources/db/changelog/NNN-reference-data.yaml, oms-core/src/main/resources/db/changelog/data/NNN-instruments.csv, oms-core/src/main/resources/db/changelog/data/NNN-accounts.csv, oms-core/src/main/resources/db/changelog/db.changelog-master.yaml
  - action: changesets exactly as the design's Data & Persistence (tag, `instrument` table, `account` table, `loadData` seeds, each with rollback; no context; not added to publication `oms_history`); CSV content = the T-1 lists; no edit to existing changelogs
  - verify: `UT org.example.oms.model.ReferenceDataSeedTest` passes
- [x] **T-4** Add entities `Instrument`, `Account`, repositories `InstrumentRepository`, `AccountRepository` and `ReferenceDataService` (AC-3, AC-4, AC-5)
  - files: oms-core/src/main/java/org/example/oms/model/Instrument.java, oms-core/src/main/java/org/example/oms/model/Account.java, oms-core/src/main/java/org/example/oms/repository/InstrumentRepository.java, oms-core/src/main/java/org/example/oms/repository/AccountRepository.java, oms-core/src/main/java/org/example/oms/service/ReferenceDataService.java, oms-core/src/test/java/org/example/oms/service/ReferenceDataServiceTest.java
  - action: test first: `ReferenceDataServiceTest` (Mockito): null/blank gives false without a repository call, otherwise delegates to `existsBySymbolAndActiveTrue` / `existsByAccountIdAndActiveTrue`. Then the classes as design §4 (`@Transactional(readOnly = true)`, constructor injection, mapping matching `ddl-auto: validate`)
  - verify: `UT org.example.oms.service.ReferenceDataServiceTest` passes, then `IT org.example.oms.integration.LiquibaseMigrationIntegrationTest` passes (changelog applies, entities validate)

### Order rules

- [x] **T-5** Write the failing `OrderRulesTest` with a case table for all 18 rule ids (AC-1, AC-2, AC-3, AC-4, AC-7, AC-8)
  - files: oms-core/src/test/java/org/example/oms/service/command/validation/OrderRulesTest.java
  - action: `Map<String, RuleCase(passingOrder, refusingOrder(s), expectedMessage)>` keyed by the 18 ids of the design's table; `ReferenceDataService` and `OrderRepository` mocked. Parameterized `#eachRulePassesItsCase` and `#eachRuleRefusesItsCase` (price-positive and stop-px-positive with 0 and -1, STOP and STOP_LIMIT; instrument-known / account-known absent and inactive; the 13 pre-existing rules' messages as literals copied from today's `ValidateOrderTask`); guard `#everyDeclaredRuleHasACase` (declared ids == case keys, failure names missing ids both ways); `#ruleIdsAreUnique`
  - verify: `UT org.example.oms.service.command.validation.OrderRulesTest` fails (no `OrderRules` yet)
- [x] **T-6** Implement `OrderRuleInput`, `OrderRule` and `OrderRules` with the 18 declared rules (AC-1, AC-2, AC-3, AC-4, AC-7, AC-8)
  - files: oms-core/src/main/java/org/example/oms/service/command/validation/OrderRuleInput.java, oms-core/src/main/java/org/example/oms/service/command/validation/OrderRule.java, oms-core/src/main/java/org/example/oms/service/command/validation/OrderRules.java
  - action: records and component as design §1; list in the table's order, unmodifiable, `IllegalStateException` on a duplicate id; rules 16–17 use `ReferenceDataService` and guard blank values; rule 18 keeps today's parent lookup via `OrderRepository`
  - verify: `UT org.example.oms.service.command.validation.OrderRulesTest` passes
- [x] **T-7** Add failing `ValidateOrderTaskTest` cases, then make `ValidateOrderTask` evaluate `OrderRules` (AC-2, AC-8)
  - files: oms-core/src/test/java/org/example/oms/service/command/tasks/ValidateOrderTaskTest.java, oms-core/src/main/java/org/example/oms/service/command/tasks/ValidateOrderTask.java
  - action: test first: new `#stopLimitWithoutPriceIsRefused`, `#stopWithNonPositiveStopPxIsRefused`, `#firstFailingRuleWins` (symbol-required beats price-positive), using a real `OrderRules` with mocked `ReferenceDataService` (returns true) and `OrderRepository`; existing methods keep their assertions, only construction changes. Then the task as design §2: constructor `(OrderRules, Clock)`, "Order is null" guard kept, `GTC_NOT_SUPPORTED` kept on the class, refusal logged at INFO with rule id and clOrdId; class name and pipeline position unchanged
  - verify: `UT org.example.oms.service.command.tasks.ValidateOrderTaskTest` passes, and `cd oms-core && ./gradlew test` passes (SPEC-0108 pipeline-sequence test and SPEC-0109 architecture tests included)

### Placement price

- [x] **T-8** Refuse a non-positive placement price in `ValidatePlacementTask` (AC-6)
  - files: oms-core/src/test/java/org/example/oms/service/place/tasks/ValidatePlacementTaskTest.java, oms-core/src/main/java/org/example/oms/service/place/tasks/ValidatePlacementTask.java
  - action: test first: new class `ValidatePlacementTaskTest#refusesNonPositivePrice` (0 and -1 refused with `price must be positive`; absent or positive price passes this check); then the check after the quantity checks, before LIMIT-needs-price (design §3)
  - verify: `UT org.example.oms.service.place.tasks.ValidatePlacementTaskTest` passes

### Integration: HTTP, Kafka, existing suites

- [x] **T-9** Keep the shared test database seeded: exclude the reference tables from the replay-harness truncate and register random accounts in `ExecutionViewQueryIntegrationTest` (AC-5)
  - files: oms-core/src/test/java/org/example/oms/replay/ReplayHarnessIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/ExecutionViewQueryIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/ReferenceDataFixtures.java
  - action: the truncate query also excludes `instrument` and `account`; `ReferenceDataFixtures.activeAccount(JdbcTemplate, String)` (`insert … on conflict do nothing`) is called in set-up before each random-account `createLiveOrder`; no assertion changed. Grep the tests for other bulk deletes (`truncate`, `deleteAll`, `delete from`) and handle any that would hit the reference tables
  - verify: `IT org.example.oms.replay.ReplayHarnessIntegrationTest` and `IT org.example.oms.integration.ExecutionViewQueryIntegrationTest` pass; the grep result is recorded under Notes
- [x] **T-10** Write and pass `OrderValidationIntegrationTest` over HTTP (AC-1, AC-3, AC-4, AC-5)
  - files: oms-core/src/test/java/org/example/oms/integration/OrderValidationIntegrationTest.java
  - action: extends `AbstractKafkaPostgresIntegrationTest`. `#limitOrderWithNonPositivePriceIsRefused` (params 0, -1: 400, `FAILED`, `Price must be positive`, no `orders` / `order_events` / `outbox` row); `#unknownInstrumentIsRefused` (ZZZZ); `#inactiveInstrumentIsRefused` (inserts inactive `ZZZI`, removed after); `#unknownAccountIsRefused` (ACC-NOPE); `#inactiveAccountIsRefused` (inserts inactive `ACC-INACTIVE`, removed after); `#validOrderForSeededInstrumentAndAccountIsAccepted` (LIMIT, STOP, STOP_LIMIT with positive prices on a seeded symbol/account: 201, NEW/LIVE as today, one `order_events` row)
  - verify: `IT org.example.oms.integration.OrderValidationIntegrationTest` passes
- [x] **T-11** Add the Kafka refusal test `CommandListenerKafkaIntegrationTest#createForUnknownInstrumentIsNotPersisted` (AC-3)
  - files: oms-core/src/test/java/org/example/oms/integration/CommandListenerKafkaIntegrationTest.java
  - action: sibling of `gtdCreateWithoutExpireTimeIsNotPersisted`: a Kafka create for `ZZZZ` is consumed, `command_log` outcome not `APPLIED` with a message naming `ZZZZ`, no `orders` row, nothing on the DLT
  - verify: `IT org.example.oms.integration.CommandListenerKafkaIntegrationTest` passes
- [x] **T-12** Add the placement refusal test `OrderPlaceIntegrationTest#refusesNonPositivePlacementPrice` (AC-6)
  - files: oms-core/src/test/java/org/example/oms/integration/OrderPlaceIntegrationTest.java
  - action: sibling of `refusesNonPositiveQuantity`: `OrderPlaceCmd` with `price: 0` for a LIVE client order gives 400 problem `urn:oms:error:placement-refused`, detail `price must be positive`; client order `placeQty` unchanged, no child order
  - verify: `IT org.example.oms.integration.OrderPlaceIntegrationTest` passes
- [x] **T-13** Run the full oms-core suite with no assertion changes (AC-5, AC-8)
  - files: none expected. If a test names an unseeded value, add it to the T-3 seed CSVs (a seed change, never an assertion change) and record it under Notes
  - verify: `cd oms-core && ./gradlew check` passes (unit + integration, `ClientOrderIntegrationTest` and `LoadSuiteRunnerTest` included), and `git diff` shows no assertion change in pre-existing test classes beyond the additions of T-7, T-9, T-11 and T-12

### Knowledge base

- [x] **T-14** Update FR-002 and the validation-engine status note (AC-7)
  - files: oms-knowledge-base/capabilities/functional-requirements/FR-002-validate-new-orders.md, oms-knowledge-base/framework/validation-engine.md
  - action: FR-002 lists every rule id with its message (five new create rules and the placement price), `implementation: built`, sources add `OrderRules.java` and `OrderRulesTest.java`; validation-engine notes the declared list (`OrderRules`, `OrderRule`) evaluated by `ValidateOrderTask`, with the generic engine and asset-class factories still unbuilt
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` exits 0
- [x] **T-15** Close TD-4 and document the reference data (AC-3, AC-4)
  - files: oms-knowledge-base/architecture/technical-debt/technical-debt-register.md, oms-knowledge-base/domain/model/reference-data.md, oms-knowledge-base/domain/model/index.md, oms-knowledge-base/domain/model/glossary.md, oms-knowledge-base/domain/model/order.md
  - action: TD-4 closed with a pointer to SPEC-0102; new `reference-data.md` (tables, what "active" means, changes via a new changelog, no foreign key from `orders`, the seeded account set with ACC-SMOKE for the smoke scripts and the SPEC-0110 e2e journey), linked from index and glossary (instrument, account); one line in `order.md` that `symbol` and `account` must name active reference data at creation
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` exits 0 and the TD-4 row in the register is marked closed

### Verification

- [x] **T-16** Run spec verify
  - verify: `node specs/tools/spec.mjs verify SPEC-0102` exits 0

## Notes

- **Account set: the plan brief overrides the design's D7.** `ACC-E2E` is **not** seeded. SPEC-0110's
  browser e2e journey uses `ACC-SMOKE` (venue XSIM from SPEC-0104), which the seed already holds.
  `ReferenceDataSeedTest` asserts ACC-E2E is absent so it cannot creep back. The seed includes at least
  `load-account`, `ACC-PERF`, `ACC-SMOKE`, `ACC-EXP`, `ACC-1`, `A1` and the symbols `AAPL`, `INTC`,
  `BTCUSD`, plus everything the T-1 grep finds. SPEC-0103 then gives every seeded account high USD limits.
- No contract change, no build or config change, and no human step (no commit) in this ticket.
- **Changelog number:** 027 was the next free one (highest before: 026-order-notices).
- **Inventory (T-1), 2026-12-05.** Greps over `oms-core/src`, `oms-core/scripts`, `tools/`,
  `mission-control/src`, `oms-ui/frontend/src`, `oms-ui/frontend/e2e`, `oms-exchange-simulator/src`,
  `oms-price-service/src`, `oms-streaming-service/src` and `oms-core/scripts/order-generator.ipynb`:
  - `grep -rhoE '\bACC[A-Z0-9_-]*\b'`, `grep -rhoE '[A-Za-z0-9]+-account(-[0-9]+)?'`,
    `grep -rhoiE 'account["'"'"']?\s*[:=(,]\s*["'"'"'][^"'"'"']+["'"'"']'` (accounts);
  - `grep -rhoiE 'symbol[^A-Za-z0-9]{1,8}[A-Z][A-Z0-9./_-]{1,12}'` (symbols); plus the `.ps1`
    bodies (`"account":"…"`, `"symbol":"…"`) and `tools/api-templates/orders.http`.
  - **Instruments (33):** AAPL, MSFT, IBM, NVDA, INTC, ORCL, BTCUSD, ADBE, AMD, AMZN, BAC, COST, CSCO,
    CVX, DIS, GOOGL, HD, JNJ, JPM, KO, MA, MCD, META, NFLX, NKE, PFE, PG, PYPL, QCOM, TSLA, V, WMT, XOM.
    The grep found no symbol beyond the design's list.
  - **Accounts (54):** ACC-SMOKE, ACC-PERF, load-account, replay-account, mc-account, golden-account,
    test-account, account-01 … account-10, A1, ACC, ACC-1, ACC-2, ACCT-1, ACC-CL, ACC-CQ, ACC-DLT,
    ACC-DUP, ACC-EOD, ACC-ES, ACC-EVT, ACC-EXCH, ACC-EXP, ACC-GTD, ACC-HDR, ACC-HOLD, ACC-HOT,
    ACC-INSTR, ACC-KAFKA, ACC-LC, ACC-META, ACC-OE, ACC-OLD, ACC-OTLP, ACC-PREC, ACC-PRJ, ACC-Q,
    ACC-SEARCH, ACC-SPREAD, ACC-TRC, ACC-TREE, ACC-TWO, ACC-UPCAST, ACC-VER, ACC-W, ACC-WS.
    New against the design's list: `ACC-UPCAST` (SPEC-0111's SnapshotUpcastIntegrationTest), `ACC-2`
    (oms-ui OrderEntry.test.tsx), `test-account` (the OpenAPI example on CommandController).
  - **Deliberate exclusions:** `ACC-E2E` (plan brief), `ZZZZ`, `ZZZI`, `ACC-NOPE`, `ACC-INACTIVE`
    (the tests' unknown / inactive values), per-run `ACC-QA-<run>`, `ACC-QB-<run>`, `ACC-QN-<uuid>`,
    `ACC-QO-<uuid>` (registered by `ReferenceDataFixtures`), `XXXX` (RetentionJobIntegrationTest
    writes it with SQL after creation), `IBMX`, `NOLAST`, `ZERO` (exchange-simulator unit tests that
    never reach oms-core), and non-values (`ACCEPT`, `ACCOUNTS_KEY`, `oe-account`/`entry-account`
    are HTML ids in OrderEntry.tsx).
  - Smoke and load clients checked: lgtm-smoke-test.ps1 and query-service-smoke-test.ps1
    (ACC-SMOKE/AAPL), instrumentation-overhead.ps1 (ACC-PERF/AAPL), LoadSuiteRunnerTest
    (load-account/AAPL), oms-ui e2e `order-fill.spec.ts` (default ACC-SMOKE/AAPL), orders.http
    (account-01; INTC, AAPL, MSFT): all seeded.
- **Bulk deletes (T-9):** `grep -rn -i 'truncate\|deleteAll\|delete from' oms-core/src/test/java`.
  Only `ReplayHarnessIntegrationTest`'s `truncate … cascade` of every public table touches the
  reference tables; it now excludes `instrument` and `account`. The others delete from `orders`,
  `order_events`, `outbox`, `executions`, `command_log` or `replication_heartbeat` only.
- **Created order state (T-10):** the design said "NEW/LIVE as today"; a created market order is in
  UNACK (NEW → UNACK in `SetOrderStateTask`), so `OrderValidationIntegrationTest` asserts UNACK.
- **Kafka refusal (T-11):** "nothing on the DLT" is asserted as command_log outcome `REFUSED`: a
  refused command is acknowledged by the listener, only a failing one is dead-lettered.
