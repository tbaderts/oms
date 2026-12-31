import type { EventSource, KafkaRecord, Topics } from '../../src/server/kafka/EventConsumer';
import type { TrackerEvent } from '../../src/shared/types';

export const TOPICS: Topics = { orders: 'oms_orders', executions: 'oms_order_executions' };

/** Stands in for Kafka: tests push events, which arrive as decoded records; `failJoin` simulates a group that never joins. */
export class InMemoryEventSource implements EventSource {
  decodeErrors = 0;
  started: string[] = [];
  stopped = 0;
  private listener: ((record: KafkaRecord) => void) | null = null;
  private offset = 0;

  constructor(private readonly failJoin = false) {}

  async start(groupId: string, onRecord: (record: KafkaRecord) => void): Promise<void> {
    if (this.failJoin) throw new Error(`consumer group ${groupId} did not join`);
    this.started.push(groupId);
    this.listener = onRecord;
  }

  async stop(): Promise<void> {
    this.stopped++;
    this.listener = null;
  }

  push(ev: TrackerEvent): void {
    const { kind, ...value } = ev;
    this.listener?.({ topic: kind === 'order' ? TOPICS.orders : TOPICS.executions, partition: 0, offset: String(this.offset++), key: ev.orderId, headers: {}, value });
  }
}

export function orderEvent(sessionId: string, clOrdId: string, orderId: string, version: number, state: string, rejectReason: string | null = null): TrackerEvent {
  return { kind: 'order', sessionId, clOrdId, orderId, version, state, rejectReason, orderReceivedTime: null, ackTime: null, marketSendTime: null, marketAckTime: null };
}

export function execEvent(sessionId: string, clOrdId: string, orderId: string, execId: string, orderVersion: number): TrackerEvent {
  return { kind: 'execution', sessionId, clOrdId, orderId, execId, orderVersion, state: 'FILLED' };
}
