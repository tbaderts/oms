import type { KafkaRecord, Topics } from '../../../src/server/kafka/EventConsumer';
import { decimal } from './decimals';

/** An order as one message of oms_orders shows it. */
export interface OrderSnapshot {
  orderId: string;
  clOrdId: string | null;
  version: number;
  state: string | null;
  cancelState: string | null;
  orderQty: number | null;
  price: number | null;
  cumQty: number | null;
  leavesQty: number | null;
  rejectReason: string | null;
}

/** One record of oms_order_executions. */
export interface ExecutionRecord {
  orderId: string;
  execId: string;
  orderVersion: number;
  execType: string | null;
  execRefId: string | null;
  lastQty: number | null;
  lastPx: number | null;
}

const text = (v: unknown): string | null => (v === null || v === undefined ? null : String(v));

/** What Kafka said about the orders of one session, without repeats (SPEC-0197). */
export class OrderRecords {
  private readonly orders: OrderSnapshot[] = [];
  private readonly fills: ExecutionRecord[] = [];
  private readonly waiting = new Set<() => void>();

  constructor(
    readonly sessionId: string,
    private readonly topics: Topics,
  ) {}

  add({ topic, value }: KafkaRecord): void {
    if (value.sessionId !== this.sessionId) return;
    if (topic === this.topics.orders) this.addOrder(value);
    else if (topic === this.topics.executions) this.addExecution(value);
    for (const check of [...this.waiting]) check();
  }

  /** In order of arrival. */
  snapshots(orderId: string): OrderSnapshot[] {
    return this.orders.filter((o) => o.orderId === orderId);
  }

  executions(orderId: string): ExecutionRecord[] {
    return this.fills.filter((e) => e.orderId === orderId);
  }

  orderIdsOf(clOrdId: string): string[] {
    return [...new Set(this.orders.filter((o) => o.clOrdId === clOrdId).map((o) => o.orderId))];
  }

  /**
   * What `find` returns, tried now and after every record; undefined when the limit passes first. An error
   * of `find` goes to the caller: thrown into the Kafka reader, it would end the reading for every scenario.
   */
  until<T>(find: () => T | undefined, limitMs: number): Promise<T | undefined> {
    return new Promise((resolve, reject) => {
      const end = (settle: () => void) => {
        clearTimeout(timer);
        this.waiting.delete(check);
        settle();
      };
      const check = () => {
        try {
          const found = find();
          if (found !== undefined) end(() => resolve(found));
        } catch (e) {
          end(() => reject(e as Error));
        }
      };
      const timer = setTimeout(() => end(() => resolve(undefined)), limitMs);
      this.waiting.add(check);
      check();
    });
  }

  private addOrder(v: Record<string, unknown>): void {
    const orderId = String(v.orderId);
    const version = Number(v.version);
    if (this.orders.some((o) => o.orderId === orderId && o.version === version)) return;
    this.orders.push({
      orderId,
      clOrdId: text(v.clOrdId),
      version,
      state: text(v.state),
      cancelState: text(v.cancelState),
      orderQty: decimal(v.orderQty),
      price: decimal(v.price),
      cumQty: decimal(v.cumQty),
      leavesQty: decimal(v.leavesQty),
      rejectReason: text(v.rejectReason),
    });
  }

  private addExecution(v: Record<string, unknown>): void {
    const [orderId, execId, orderVersion] = [String(v.orderId), String(v.execId), Number(v.orderVersion)];
    if (this.fills.some((e) => e.orderId === orderId && e.execId === execId && e.orderVersion === orderVersion)) return;
    this.fills.push({ orderId, execId, orderVersion, execType: text(v.execType), execRefId: text(v.execRefId), lastQty: decimal(v.lastQty), lastPx: decimal(v.lastPx) });
  }
}
