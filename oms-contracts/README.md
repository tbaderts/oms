# oms-contracts

**The single source of truth for every contract shared between OMS services.** It holds the OpenAPI
specifications and the Avro schemas, and publishes the model classes generated from them.

This is a plain Java library: no Spring Boot, no `bootJar`, nothing to run.

## Purpose

Before this module, all three service modules carried byte-identical copies of the three OpenAPI
specs, and two carried copies of the Avro schemas. Keeping them aligned was a manual step that
nobody could enforce, and it had already failed: the command envelope schema declared three command types
in oms-core and six in oms-streaming-service — the same record name, the same schema registry, two
different schemas.

The Avro schemas were also matched by `**/src/main/avro/` in `.gitignore`, so the Kafka wire contract
was only in version control by accident in one module and not at all in the other. `.gitignore` now
carries an explicit exception for this directory.

## What it publishes

| Artifact | Contents |
| --- | --- |
| Generated models | `org.omslab.common.model.cmd`, `.query`, `.marketdata`, `.simulator`, `.msg` |
| Raw specs | `META-INF/oms-contracts/openapi/`, `META-INF/oms-contracts/avro/` in the same jar |

Model classes only. API interfaces are each service's own business: oms-core, oms-price-service,
oms-exchange-simulator and oms-ui generate the servlet interfaces they implement from these specs, and a reactive service could
generate reactive ones from the same source without this module having an opinion.

## Layout

```text
src/main/openapi/     oms-cmd-api.yml, oms-query-api.yml, oms-marketdata-api.yml,
                      oms-simulator-api.yml, schema.yml
src/main/avro/        38 .avsc files -> org.omslab.common.model.msg
src/registry/java/    SchemaRegistrar, run by `registerSchemas`; not in the published jar
```

## Usage

| Module | Depends on | Still generates locally |
| --- | --- | --- |
| oms-core | models + specs | `ExecuteApi`, `SearchApi`, `OrdersApi`, `ExecutionsApi`, `AdminApi`, `RedriveApi` (servlet) |
| oms-price-service | models + specs | `MarketDataApi` (servlet) |
| oms-ui | models + specs | `MarketDataApi` (servlet), which it forwards |
| oms-streaming-service | models | nothing |
| oms-exchange-simulator | models + specs | `VenueInstructionsApi` (servlet) |

Each consumer's `settings.gradle` has `includeBuild('../oms-contracts')`, so a module still builds
on its own with `cd <module> && ./gradlew build`. The root composite picks it up transitively.

## Changing a contract

1. Edit the spec or schema here.
2. `./gradlew build` from the repository root, or `cd oms-contracts && ./gradlew build`.
3. Every consumer sees the change on its next compile.

For Avro, remember the schemas are a **wire contract** against a shared registry. Adding a field
requires a `"default"` for the change to stay backward compatible; renaming or removing one is a
breaking change regardless of what the compiler says.

## Registering schemas

The services run with `auto.register.schemas=false` (SPEC-0025), so the schemas they write are
registered from here:

```bash
./gradlew registerSchemas -PregistryUrl=http://<registry>:8081   # default: $REGISTRY_URL, then localhost:8081
```

It registers one subject per command record (`commands-<record full name>`, the
`TopicRecordNameStrategy` subjects of the `commands` topic) and the event subjects
`oms_orders-value`, `oms_executions-value` and `oms_order_executions-value`. Every subject is
checked for compatibility first; if any is incompatible the task fails naming it, and nothing is
registered. The docker-compose setup keeps auto-registration on, so local runs need no step.

## Guard

`./gradlew check` runs `verifyContracts`, which fails the build if any service module has
reintroduced its own `src/main/avro` or `src/main/openapi` directory. The duplication this module
removes is easy to recreate by accident, so it is checked rather than merely documented.
