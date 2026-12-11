# Design — SPEC-0120: Remove the architecture review leftovers (TD-17)

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

**The generator settings.** Four build files run the OpenAPI generator (`org.openapi.generator`
7.24.0, `generatorName = "spring"`), all with `useSpringBoot3: "true"`:

| File | Where | Generates |
|---|---|---|
| `oms-contracts/build.gradle` | `modelGeneratorOptions` (line ~103) | cmd, query and marketdata models |
| `oms-core/build.gradle` | `apiGeneratorOptions` (line ~134) | `ExecuteApi`, `RedriveApi`, `SearchApi`, `OrdersApi`, `ExecutionsApi`, `AdminApi` |
| `oms-price-service/build.gradle` | `openApiGenerateMarketData` configOptions (line ~74) | `MarketDataApi` |
| `oms-ui/build.gradle` | `openApiGenerateMarketData` configOptions (line ~60) | `MarketDataApi` |

`SpringCodegen` 7.24.0 accepts `useSpringBoot4`. A scratch run (an init script that swapped
`useSpringBoot3` for `useSpringBoot4` and redirected the output) gave sources equal to today's in all
four modules, except the `@Generated(... date = ...)` line: `diff -r -I '@Generated(value'` reported
0 differing files.

**`buildDir`.** Gradle deprecates it.
- oms-core: `outputDir = "$buildDir/generated".toString()` in `openApiGenerateCmd` and
  `openApiGenerateQuery`, and `sourceSets.main.java.srcDirs += "$buildDir/generated/src/main/java"`.
- oms-ui: `workDir = file("${project.buildDir}/nodejs")` and `npmWorkDir = file("${project.buildDir}/npm")`
  in the `node {}` block (gradle-node-plugin 7.1.0), and `into "${project.buildDir}/resources/main/static"`
  in `copyReactBuild`.
- Every other build file already uses `layout.buildDirectory`, for example oms-price-service's
  `outputDir = layout.buildDirectory.dir("generated").get().asFile.toString()`.

**Test files in main resources.** These are the only `test.*` files under any `src/main/resources`:
- `oms-core/src/main/resources/test.txt`: 32 lines of `newOrderTx`, `acceptOrderTx` and
  `rejectOrderTx` JSON;
- `oms-streaming-service/src/main/resources/static/test.html`: an RSocket page without a token.

Nothing references either file.

**The closest existing example.** `verifyContracts` in `oms-contracts/build.gradle` (line ~166): a
`doLast` task that scans the sibling modules from `rootDir`, throws a `GradleException` listing what
it found, and is wired into `check`. oms-streaming-service's `verifyNoSpringKafka` is the same idea.
For the 404, `TestStreamControllerTest` shows how to drive the streaming service's HTTP side with
`WebTestClient` on a random port, with Kafka off and a mocked provider.

## Approach

**1. Generator.** In each of the four files, replace `useSpringBoot3: "true"` with
`useSpringBoot4: "true"`. Regenerate through the normal build.

**2. `buildDir`.**
- oms-core:
  - both `outputDir` values become `layout.buildDirectory.dir("generated").get().asFile.toString()`,
    as in oms-price-service;
  - the source set becomes `sourceSets.main.java.srcDirs += layout.buildDirectory.dir("generated/src/main/java")`.
- oms-ui:
  - `workDir = layout.buildDirectory.dir("nodejs")` and `npmWorkDir = layout.buildDirectory.dir("npm")`.
    Both are `DirectoryProperty` in gradle-node-plugin 7.x;
  - `into layout.buildDirectory.dir("resources/main/static")`.

**3. Delete** `oms-core/src/main/resources/test.txt` and
`oms-streaming-service/src/main/resources/static/test.html` with `git rm`. The `static/` folder is
then empty and goes too.

**4. Regression check.** A new task in `oms-contracts/build.gradle`, wired into `check` like
`verifyContracts`:

```groovy
tasks.register('verifyBuildHygiene') {
    group = 'verification'
    description = 'Fails on the TD-17 leftovers (SPEC-0120): Boot 3 generator output, buildDir, test files in main resources.'
    doLast {
        def repo = new File(rootDir, '..').canonicalFile
        def modules = repo.listFiles().findAll { new File(it, 'build.gradle').exists() }
        def problems = []
        for (dir in modules) {
            def gradle = new File(dir, 'build.gradle')
            def text = gradle.text
            if (text =~ /useSpringBoot3/) problems << "${dir.name}/build.gradle: useSpringBoot3 (use useSpringBoot4: \"true\")"
            if (text =~ /generatorName\s*=\s*["']spring["']/ && !(text =~ /useSpringBoot4\s*:\s*["']true["']/))
                problems << "${dir.name}/build.gradle: the spring generator runs without useSpringBoot4: \"true\""
            if (text =~ /\bbuildDir\b/) problems << "${dir.name}/build.gradle: buildDir is deprecated (use layout.buildDirectory)"
            def resources = new File(dir, 'src/main/resources')
            if (resources.directory) resources.eachFileRecurse(groovy.io.FileType.FILES) { f ->
                if (f.name ==~ /test\..*/) problems << "${repo.toPath().relativize(f.toPath())}: a test file in main resources"
            }
        }
        if (problems) throw new GradleException("Build leftovers (TD-17):\n  " + problems.join("\n  "))
    }
}
tasks.named('check') { dependsOn 'verifyBuildHygiene' }
```

- **Scope.** The scan covers every directory beside oms-contracts that has a `build.gradle`: the
  seven modules and the root build. `\bbuildDir\b` does not match `buildDirectory`.
- **Standalone builds (P-18).** When oms-contracts is built on its own, the scan finds only what is
  checked out next to it, as `verifyContracts` does.

**5. A 404 test.** `org.example.streaming.controller.StaticTestPageGoneTest#testHtmlIsNotServed` uses
the `TestStreamControllerTest` setup (random port, `streaming.kafka.enabled=false`, a
`@MockitoBean EventStreamProvider`) and asserts `GET /test.html` → 404.

**6. Knowledge base.**
- The technical-debt register: remove the TD-17 row from the open table, and add a paragraph under
  "Resolved since the reviews": "TD-17, … resolved by SPEC-0120: the generator targets Spring Boot 4
  (identical output), the test files are deleted, `layout.buildDirectory` throughout, and
  oms-contracts' `verifyBuildHygiene` keeps it so." Re-stamp `updated`.
- `log.md` gets an entry.

| What Changes (proposal) | Where |
|---|---|
| `useSpringBoot4` in every spring generator task | four `build.gradle` files |
| Test files deleted, `/test.html` → 404 | `git rm`; `StaticTestPageGoneTest` |
| `layout.buildDirectory` in oms-core and oms-ui | two `build.gradle` files |
| A regression check | `oms-contracts/build.gradle` → `verifyBuildHygiene` |
| TD-17 resolved | the register, `log.md` |

## Contract Changes

None — no OpenAPI or Avro spec changes. The generator option changes how code is generated, not what
is generated: the scratch diff shows identical sources (P-04 is unaffected).

## Data & Persistence

None.

## Events & Messaging

None.

## Domain, State & Orchestration

None.

## Alternatives & Decisions

- **Decision: switch to `useSpringBoot4`.**
  - Rejected: keeping `useSpringBoot3` with a note. The output is identical, so a note would only
    defend a setting that targets the wrong Boot version.
- **Decision: delete the test files.**
  - Rejected: moving them to `src/test/resources`. No test reads them, `test.txt` uses a command
    format oms-core no longer accepts, and `test.html` cannot authenticate. Git history keeps both.
- **Decision: one regression task in oms-contracts, beside `verifyContracts`.**
  - Rejected: a check in each module. Seven copies of the same scan.
  - Rejected: a docs-check rule. docs-check is about documentation, and build files are not.
- **Decision: also fix oms-ui.** It has the same two leftovers, and the check would fail on it
  anyway.
- **No new dependency.** The build changes are the generator option and the `buildDir`
  replacements, justified above.

## Risks & Mitigations

- **A future generator upgrade emits different code under `useSpringBoot4`.** That is the intended
  target. Compilation and the module tests catch a break at upgrade time.
- **gradle-node-plugin's `workDir` does not accept a `Provider<Directory>`.** It does in 7.x
  (`DirectoryProperty`). If not, `layout.buildDirectory.dir("nodejs").get().asFile` is the
  fallback. Either way, oms-ui's `./gradlew check` proves it.
- **`verifyBuildHygiene` false positive**, for example a comment mentioning `buildDir`. The message
  names the file and the term, and the fix is to reword the comment. None exists today.

## Test Strategy

| AC | Level | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | build | `oms-contracts` `./gradlew verifyBuildHygiene` (in `check`) | Run before the fixes, it fails, listing the four `useSpringBoot3` files, the two files that use `buildDir` (oms-core, oms-ui) and the two test files (red). After the fixes it passes (green) |
| AC-2 | build | `./gradlew check` in oms-contracts, oms-core, oms-price-service and oms-ui; scratch diff | All pass after the switch. `diff -r -I '@Generated(value'` between the Boot 3 and Boot 4 generations reports 0 differing files (recorded in verification.md) |
| AC-3 | build | `verifyBuildHygiene` (same run as AC-1) | It reports `test.*` under `src/main/resources` before the deletion, and nothing after |
| AC-4 | integration | `org.example.streaming.controller.StaticTestPageGoneTest#testHtmlIsNotServed` | `GET /test.html` → 404 on a running service. Red first: it fails while `static/test.html` exists |
| AC-5 | repo | `tools/docs-check/test/repo.test.mjs#knowledge base has no errors, deprecated documents or archive` (okf-check 0 errors); a grep for an open TD-17 row | The register has no `| TD-17 |` row, and its Resolved section names TD-17 and SPEC-0120 |

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | comply | No contract moves. The generator options change in place, and `verifyContracts` still runs |
| P-02 | Specification before code, generated models only | comply | The models and interfaces are still generated from the same specs |
| P-03 | Never edit generated code | comply | Only generator options change; the generated code is rebuilt by the build |
| P-04 | Contracts evolve compatibly | comply | No spec change, and the generated sources are identical |
| P-05 | Every state change is recorded in the event log | n/a | No order state touched |
| P-06 | Kafka only through the transactional outbox | n/a | No messaging change |
| P-07 | Schema changes through new Liquibase changesets | n/a | No database change |
| P-08 | Concurrency and idempotency are explicit | n/a | No runtime path changed |
| P-09 | Commands and queries stay separate | n/a | The same interfaces are generated |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No transition changed |
| P-11 | Layering and conventions | comply | `layout.buildDirectory` as the other modules use it; the check follows `verifyContracts` |
| P-12 | Jackson 3 only | n/a | No Jackson code touched. `useJackson3` is out of scope (proposal), and the output is identical either way |
| P-13 | Errors and validation follow the framework specs | n/a | No error path changed |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | `verifyBuildHygiene` and `StaticTestPageGoneTest` are run red before the fixes |
| P-15 | Observability | n/a | No telemetry change |
| P-16 | Security | comply | Removes a page that loaded scripts from unpkg and was served without authentication |
| P-17 | Simplicity and dependencies | comply | No new dependency. Build changes: the generator option, `buildDir` replaced, one verification task (Alternatives & Decisions) |
| P-18 | Modules build standalone | comply | The check scans only the sibling directories that exist, like `verifyContracts`. Each module's build stays self-contained |
| P-19 | Documentation follows behaviour | comply | The register resolves TD-17 and `log.md` has an entry. CLAUDE.md does not name the generator option |

## Knowledge Base Updates

- `architecture/technical-debt/technical-debt-register.md`: TD-17 moves to "Resolved since the
  reviews". Re-stamp `updated`.
- `log.md`: a SPEC-0120 entry.
