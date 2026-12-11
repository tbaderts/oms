# oms-kafka-errors

**The Kafka error policy, in one copy.** Every Kafka service in the OMS decides the same way what to
do when it cannot consume or produce a record:

- retry a failure that can succeed later;
- dead-letter one that cannot;
- count and label every dead letter alike.

This plain Java library is the only copy of that policy (package `org.example.kafka.errors`). It
has no Spring Boot auto-configuration and nothing to run.

## Purpose

The policy used to exist three times, one copy each in oms-core, oms-streaming-service and
oms-exchange-simulator. Nothing kept the copies in step, and they had already started to diverge. A
change to the classification or to the dead-letter headers had to be made three times. Missing one
would mean a record that two services dead-letter and the third retries forever, or dead letters
that oms-core's dead-letter reader and redrive cannot read. With one library, every consumer and
producer gives the same answer to the same failure.

| Class | What it decides |
| --- | --- |
| `ErrorClassifier` | Whether a failure can succeed on a retry. Not retryable: data that cannot be read or written (deserialization, serialization, a record too large), programming errors (`NullPointerException`, `IllegalArgumentException`, …) and permission errors. Everything else is retryable: timeouts, I/O, an unavailable broker or database |
| `ErrorPolicyProperties` | The retry window and back-off (`kafka.error-policy.*`). A retryable failure backs off exponentially until `retry-for` has passed, then the record is dead-lettered |
| `DeadLetters` | Where dead letters go, `<source topic>.<service>.DLT`, and the headers they carry: Spring Kafka's `kafka_dlt-*` plus `dlt-source` (`consumer` or `producer`) and `dlt-service` |
| `DeadLetterTopicProvisioner` | Creates the service's dead-letter topics at start-up, with the partition count of each source topic, so they exist before the first dead letter |
| `DeadLetterMetrics` | `kafka.dead.letters{service, topic, side, exception}`, plus `kafka.dead.letters.failed` when the dead-letter topic itself refuses a record |

## Usage

The library is used by oms-core, oms-streaming-service and oms-exchange-simulator. Each one includes
it in its composite build and declares it as a dependency, so the service still builds on its own:

```groovy
// settings.gradle
includeBuild('../oms-kafka-errors')

// build.gradle
implementation 'org.example.oms:oms-kafka-errors'
```

Each service wires the policy into its own Kafka configuration. oms-core's `KafkaConsumerConfig`
is the reference:

- bind `ErrorPolicyProperties` from `kafka.error-policy`;
- give Spring Kafka's `DefaultErrorHandler` the `windowBackOff()`, and mark the failures
  `ErrorClassifier` rejects as not retryable;
- recover into `DeadLetters`' topic with a `DeadLetterPublishingRecoverer`, and record each dead
  letter in `DeadLetterMetrics`.

oms-streaming-service has no Spring Kafka at runtime, because it consumes with Reactor Kafka. Its
`RecordErrorPolicy` and `StreamingDeadLetterPublisher` apply the same classes by hand.

Every service has the same keys and defaults:

```yaml
kafka:
  error-policy:
    service-name: oms-streaming-service     # appears in <topic>.<service-name>.DLT
    retry-for: ${KAFKA_RETRY_FOR:PT2M}
    initial-interval: ${KAFKA_RETRY_INITIAL:PT0.5S}
    max-interval: ${KAFKA_RETRY_MAX:PT30S}
    multiplier: 2.0
```

Build and test:

```bash
./gradlew check
```

`check` includes `NoServiceCopiesTest`. It scans every sibling module and fails, naming the file,
if any of the five classes or their tests reappears in a service. Change the policy here, never in
a service.

## Further reading

- [Kafka messaging patterns](../oms-knowledge-base/architecture/patterns/kafka-messaging.md)
- [Retry failed publication (FR-024)](../oms-knowledge-base/capabilities/functional-requirements/FR-024-retry-failed-publication.md)
