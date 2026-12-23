# Tasks — SPEC-0140: Alert on measured conditions that raise none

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

- [ ] **T-1** Add the case `the command consumer's lag fires` to `rule-tests.yml` for the existing rule `oms-kafka-consumer-lag`: `kafka_consumergroup_lag{consumergroup="orders-group", topic="commands"}` above 1,000 for 5 minutes fires with that group. It tests a rule that exists, so it should pass at once; a failure is a finding about that rule and is recorded under Notes before anything is changed (AC-8)
  - files: oms-core/src/test/resources/alerting/rule-tests.yml
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.AlertRuleEvaluationTest'` passes
- [ ] **T-2** Add the failing cases for the two command rules to `rule-tests.yml`: `11 failed attempts of one type in 5 min fire`, `10 failed attempts stay quiet`, `21 refusals of one type in 10 min fire`, `20 refusals stay quiet`, `applied commands stay quiet`. Then add the rules `oms-commands-failed` and `oms-commands-refused` to `oms-rules.yml` as in the design's table, with summary, description, `runbook_url`, `__dashboardUid__` and `__panelId__`, and their uids to `RULE_UIDS`; add their `### <uid>` runbook headings to observability.md (the sections are written in T-6) (AC-1, AC-2)
  - files: oms-core/grafana/provisioning/alerting/oms-rules.yml, oms-core/src/test/resources/alerting/rule-tests.yml, oms-core/src/test/java/org/example/oms/integration/AlertRulesProvisioningTest.java, oms-knowledge-base/infrastructure/observability.md
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.AlertRuleEvaluationTest' --tests 'org.example.oms.integration.AlertRulesProvisioningTest'` passes
- [ ] **T-3** Add the failing cases `one command-log write failure fires and resolves after 5 min`, `a flat counter stays quiet`, `1,001 pending rows for 5 min fire`, `1,001 for 2 min stay quiet` and `1,000 for 5 min stay quiet`. Then add the rules `oms-command-log-write-failures` and `oms-outbox-backlog-size`, their uids to `RULE_UIDS` and their runbook headings (AC-3, AC-4)
  - files: oms-core/grafana/provisioning/alerting/oms-rules.yml, oms-core/src/test/resources/alerting/rule-tests.yml, oms-core/src/test/java/org/example/oms/integration/AlertRulesProvisioningTest.java, oms-knowledge-base/infrastructure/observability.md
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.AlertRuleEvaluationTest' --tests 'org.example.oms.integration.AlertRulesProvisioningTest'` passes
- [ ] **T-4** Add the failing cases `an end-of-day failure fires with step and venue`, `a pool timeout fires`, `an absent pool counter stays quiet`, `a refused venue fact fires with its topic` and `a dead letter with another exception stays quiet`. Then add the rules `oms-end-of-day-failures`, `oms-database-pool-timeouts` and `oms-venue-fact-refused`, their uids to `RULE_UIDS` and their runbook headings (AC-5, AC-6, AC-7)
  - files: oms-core/grafana/provisioning/alerting/oms-rules.yml, oms-core/src/test/resources/alerting/rule-tests.yml, oms-core/src/test/java/org/example/oms/integration/AlertRulesProvisioningTest.java, oms-knowledge-base/infrastructure/observability.md
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.AlertRuleEvaluationTest' --tests 'org.example.oms.integration.AlertRulesProvisioningTest'` passes
- [ ] **T-5** Write `AlertRulesProvisioningTest#everyRunbookUrlPointsToAHeadingOfObservability` (each rule's `runbook_url` anchor is a `### <uid>` heading in `oms-knowledge-base/infrastructure/observability.md`). Run it with the provisioning tests: all 20 rules carry their annotations, link an existing panel, query only metrics known to `KnownMeters.ofStack`, and load into a real Grafana (AC-9, AC-10)
  - files: oms-core/src/test/java/org/example/oms/integration/AlertRulesProvisioningTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.AlertRulesProvisioningTest' --tests 'org.example.oms.integration.AlertingProvisioningContainerTest'` passes
- [ ] **T-6** Write the seven runbook sections in observability.md after `oms-database-down`, with the content the design lists for each, and say in each count rule's section that it resolves after its window although the cause may remain. Add the seven rules to the alert list, write the series names without `_total` where the page names these counters, name the new conditions in the Alerts bullet of CLAUDE.md's Monitoring section, and add the `log.md` entry (R-15 closed) (AC-9)
  - files: oms-knowledge-base/infrastructure/observability.md, oms-knowledge-base/log.md, CLAUDE.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` exits 0, and `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.AlertRulesProvisioningTest'` passes
- [ ] **T-7** Run spec verify (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6, AC-7, AC-8, AC-9, AC-10)
  - files: none
  - verify: `node specs/tools/spec.mjs verify SPEC-0140` exits 0

## Notes

- No application code changes. If a rule cannot be written on today's meters, that is a finding
  for the ticket (design D6): stop and report it, do not add a meter here.
- SPEC-0147 adds the rule `oms-event-log-inconsistent` to the same three files. Whichever ticket
  is implemented second keeps the other's rule, its uid in `RULE_UIDS` and its rule count in the
  container test (20 here, 21 with both).
- To see the rules in the running Grafana after the change, restart the `grafana` container
  (`docker compose restart grafana`); it deletes nothing.
