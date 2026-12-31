import type { TrackerEvent } from '../../shared/types.js';
import type { KafkaRecord, Topics } from '../kafka/EventConsumer.js';

const str = (v: unknown): string | null => (typeof v === 'string' ? v : null);
const num = (v: unknown): number | null => (typeof v === 'number' ? v : typeof v === 'bigint' ? Number(v) : null);

/** What the tracker needs of an order or execution record; null for a record of another topic. */
export function toTrackerEvent({ topic, value }: KafkaRecord, topics: Topics): TrackerEvent | null {
  const ids = { sessionId: str(value.sessionId), clOrdId: str(value.clOrdId), orderId: str(value.orderId) ?? '' };
  if (topic === topics.orders) {
    return {
      kind: 'order',
      ...ids,
      version: num(value.version),
      state: str(value.state),
      rejectReason: str(value.rejectReason),
      orderReceivedTime: num(value.orderReceivedTime),
      ackTime: num(value.ackTime),
      marketSendTime: num(value.marketSendTime),
      marketAckTime: num(value.marketAckTime),
    };
  }
  if (topic === topics.executions) {
    return { kind: 'execution', ...ids, execId: str(value.execId) ?? '', orderVersion: num(value.orderVersion), state: str(value.state) };
  }
  return null;
}
