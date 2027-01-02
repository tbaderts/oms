import type { Kafka } from 'kafkajs';

interface Stored {
  offset: string;
  key: Buffer | null;
  value: Buffer | null;
  headers: Record<string, Buffer>;
}

type Seek = { topic: string; partition: number; offset: string };

/**
 * One broker as a kafkajs 2.2.4 consumer sees it. What matters for where the reading starts:
 * - the group join is announced before the consumer asks for the latest offsets, and a seek made
 *   inside that announcement counts for the first fetch;
 * - with autoCommit a seek is a commit, and kafkajs has forgotten it when that fails;
 * - without autoCommit a seek is local, and a later join forgets every position.
 */
export class FakeBroker {
  private readonly logs = new Map<string, Stored[][]>();
  failOffsets = false;
  /** The consumer never joins. */
  silent = false;
  /** Every offset commit fails. */
  failCommits = false;
  connected = 0;
  private lost = false;
  private join: () => void = () => {};

  constructor(topics: Record<string, number>) {
    for (const [topic, partitions] of Object.entries(topics)) this.logs.set(topic, Array.from({ length: partitions }, () => []));
  }

  publish(topic: string, partition: number, value: Buffer): void {
    const log = this.logs.get(topic)![partition];
    log.push({ offset: String(log.length), key: null, value, headers: {} });
  }

  /** The connection is lost: nothing is delivered. */
  lose(): void {
    this.lost = true;
  }

  /** It is back: kafkajs starts its consumer again, which joins the group and has forgotten its positions. */
  restore(): void {
    this.lost = false;
    this.join();
  }

  /** The group joins again, as after a rebalance. */
  rebalance(): void {
    this.join();
  }

  kafka(): Kafka {
    const connection = { connect: async () => void this.connected++, disconnect: async () => void this.connected-- };
    return {
      admin: () => ({
        ...connection,
        fetchTopicOffsets: async (topic: string) => {
          if (this.failOffsets) throw new Error('offsets not available');
          return this.logs.get(topic)!.map((log, partition) => ({ partition, offset: String(log.length), high: String(log.length), low: '0' }));
        },
      }),
      consumer: () => this.consumer(connection),
    } as unknown as Kafka;
  }

  private consumer(connection: object) {
    const listeners: (() => void)[] = [];
    const next = new Map<string, number>();
    let topics: string[] = [];
    let running = false;
    let autoCommit = true;
    this.join = () => {
      if (!autoCommit) next.clear();
      listeners.forEach((l) => l());
    };
    return {
      ...connection,
      events: { GROUP_JOIN: 'consumer.group_join' },
      on: (_event: string, listener: () => void) => listeners.push(listener),
      subscribe: async (o: { topics: string[] }) => void (topics = o.topics),
      seek: (s: Seek) => {
        if (!running) throw new Error('Consumer group was not initialized, consumer#run must be called first');
        if (!autoCommit || !this.failCommits) next.set(`${s.topic}/${s.partition}`, Number(s.offset));
      },
      run: async ({ eachMessage, ...o }: { autoCommit?: boolean; eachMessage: (m: object) => Promise<void> }) => {
        if (this.silent) return;
        autoCommit = o.autoCommit ?? true;
        running = true;
        this.join();
        const fetch = async () => {
          for (const topic of this.lost ? [] : topics) {
            for (const [partition, log] of this.logs.get(topic)!.entries()) {
              const at = `${topic}/${partition}`;
              if (!next.has(at)) next.set(at, log.length); // "latest" is looked up only now
              while (next.get(at)! < log.length) {
                const message = log[next.get(at)!];
                next.set(at, next.get(at)! + 1);
                await eachMessage({ topic, partition, message });
              }
            }
          }
          if (this.connected > 0) setTimeout(fetch, 5);
        };
        setTimeout(fetch, 20);
      },
    };
  }
}
