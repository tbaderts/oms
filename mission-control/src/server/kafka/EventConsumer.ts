import { SchemaRegistry } from '@kafkajs/confluent-schema-registry';
import { Kafka, logLevel, type Consumer, type EachMessagePayload, type IHeaders, type KafkaMessage } from 'kafkajs';
import { silentLogger, type Logger } from '../log.js';

export interface Topics {
  orders: string;
  executions: string;
}

/** A decoded record. Nothing of it is dropped, so that a check can look at any field (SPEC-0196). */
export interface KafkaRecord {
  topic: string;
  partition: number;
  /** A string, as an offset can be larger than a safe integer. */
  offset: string;
  key: string | null;
  /** Every value of a header, in order. */
  headers: Record<string, string[]>;
  /** The decoded record with all its fields, named as in its schema. */
  value: Record<string, unknown>;
}

type Received = Pick<EachMessagePayload, 'topic' | 'partition'> & { message: Pick<KafkaMessage, 'key' | 'value' | 'offset' | 'headers'> };

/**
 * Decodes Confluent-framed Avro records (magic byte + schema id) by their writer schema, fetched
 * read-only from the Schema Registry and cached (design: Events & Messaging). Never registers a
 * schema. A record that cannot be decoded is counted and yields null; the reading goes on.
 */
export class RecordDecoder {
  decodeErrors = 0;
  private readonly registry: SchemaRegistry;

  constructor(
    registryUrl: string,
    private readonly log: Logger = silentLogger,
  ) {
    this.registry = new SchemaRegistry({ host: registryUrl });
  }

  /** null for a tombstone and for a record that cannot be decoded. */
  async decode({ topic, partition, message }: Received): Promise<KafkaRecord | null> {
    if (!message.value) return null;
    try {
      const value = (await this.registry.decode(message.value)) as Record<string, unknown>;
      return { topic, partition, offset: message.offset, key: message.key?.toString() ?? null, headers: headerValues(message.headers), value };
    } catch (e) {
      this.decodeErrors++;
      this.log.warn('undecodable record', { topic, partition, offset: message.offset, err: e });
      return null;
    }
  }
}

function headerValues(headers: IHeaders = {}): Record<string, string[]> {
  return Object.fromEntries(Object.entries(headers).map(([k, v]) => [k, (v === undefined ? [] : Array.isArray(v) ? v : [v]).map(String)]));
}

/** Where a run's order and execution records come from. Tests use an in-memory source. */
export interface EventSource {
  /** Once resolved, every record published from then on is delivered, and none that was there before start. */
  start(groupId: string, onRecord: (record: KafkaRecord) => void): Promise<void>;
  stop(): Promise<void>;
  readonly decodeErrors: number;
}

export interface KafkaOptions {
  brokers: string[];
  registryUrl: string;
  topics: Topics;
  joinTimeoutMs?: number;
  log?: Logger;
  /** Tests pass a stand-in; the default connects to `brokers`. */
  kafka?: Kafka;
}

/**
 * The kafkajs consumer of oms_orders and oms_order_executions (design D3).
 *
 * kafkajs looks up the latest offsets only after it has announced the group join, so a record
 * published in between would be skipped. The end offsets are therefore read first, and the consumer
 * seeks inside every join event, which kafkajs emits before it fetches (SPEC-0196). It keeps its own
 * position and commits nothing: the group lives for one run, and with commits kafkajs loses a seek
 * whose commit fails.
 */
export class KafkaEventSource implements EventSource {
  private consumer: Consumer | null = null;
  private readonly decoder: RecordDecoder;
  private readonly kafka: Kafka;

  constructor(private readonly o: KafkaOptions) {
    this.kafka = o.kafka ?? new Kafka({ clientId: 'mission-control', brokers: o.brokers, logLevel: logLevel.WARN, retry: { retries: 2 } });
    this.decoder = new RecordDecoder(o.registryUrl, o.log);
  }

  get decodeErrors(): number {
    return this.decoder.decodeErrors;
  }

  async start(groupId: string, onRecord: (record: KafkaRecord) => void): Promise<void> {
    const next = new Map((await this.endOffsets()).map((end) => [`${end.topic}/${end.partition}`, end]));
    const consumer = this.kafka.consumer({ groupId, sessionTimeout: 10_000, heartbeatInterval: 1000 });
    this.consumer = consumer;
    const joined = new Promise<void>((resolve, reject) => {
      const timer = setTimeout(() => reject(new Error(`consumer group ${groupId} did not join within ${this.o.joinTimeoutMs ?? 10_000} ms`)), this.o.joinTimeoutMs ?? 10_000);
      consumer.on(consumer.events.GROUP_JOIN, () => {
        clearTimeout(timer);
        try {
          for (const position of next.values()) consumer.seek(position);
          resolve();
        } catch (e) {
          reject(e as Error);
        }
      });
    });
    joined.catch(() => {}); // awaited below, unless connecting fails first
    await consumer.connect();
    await consumer.subscribe({ topics: [this.o.topics.orders, this.o.topics.executions], fromBeginning: false });
    await consumer.run({
      autoCommit: false,
      eachMessage: async (received) => {
        const record = await this.decoder.decode(received);
        if (record) onRecord(record);
        const { topic, partition, message } = received;
        next.set(`${topic}/${partition}`, { topic, partition, offset: String(BigInt(message.offset) + 1n) });
      },
    });
    await joined;
  }

  private async endOffsets(): Promise<{ topic: string; partition: number; offset: string }[]> {
    const admin = this.kafka.admin();
    try {
      await admin.connect();
      const topics = [this.o.topics.orders, this.o.topics.executions];
      const offsets = await Promise.all(topics.map(async (topic) => (await admin.fetchTopicOffsets(topic)).map(({ partition, high }) => ({ topic, partition, offset: high }))));
      return offsets.flat();
    } finally {
      await admin.disconnect().catch(() => {});
    }
  }

  async stop(): Promise<void> {
    await this.consumer?.disconnect();
    this.consumer = null;
  }
}

/** Preflight: can the brokers be reached? */
export async function checkKafka(brokers: string[], timeoutMs = 3000): Promise<string | null> {
  const admin = new Kafka({ clientId: 'mission-control-preflight', brokers, logLevel: logLevel.NOTHING, connectionTimeout: timeoutMs, requestTimeout: timeoutMs, retry: { retries: 0 } }).admin();
  try {
    await withTimeout(admin.connect(), timeoutMs);
    await withTimeout(admin.describeCluster(), timeoutMs);
    return null;
  } catch (e) {
    return (e as Error).message;
  } finally {
    // Not awaited: it waits for an open request, which a broker that hangs never answers.
    void admin.disconnect().catch(() => {});
  }
}

function withTimeout<T>(p: Promise<T>, ms: number): Promise<T> {
  return Promise.race([p, new Promise<T>((_, reject) => setTimeout(() => reject(new Error(`timeout after ${ms} ms`)), ms))]);
}
