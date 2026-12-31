import { mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { RunEngine } from '../../src/server/run/RunEngine';
import { RunStore } from '../../src/server/run/RunStore';
import type { TrackerEvent } from '../../src/shared/types';
import { FakeClock } from './FakeClock';
import { InMemoryEventSource, TOPICS, execEvent, orderEvent } from './InMemoryEventSource';

type CreateResult = Awaited<ReturnType<import('../../src/server/oms/OmsClient').OmsClient['create']>>;

const RATE = 20;
const DURATION_SEC = 6;
const STEP_MS = 7;

/**
 * Plays one fixed run on a fake clock and returns the stored report, with the random run id replaced
 * by RUN. The orders cover what a report distinguishes: fills, venue rejects, orders that never end,
 * refused creates, creates that time out after their events arrived, events that arrive before the
 * 201, and redeliveries.
 */
export async function playFixedRun(): Promise<unknown> {
  const dir = mkdtempSync(join(tmpdir(), 'mc-report-'));
  const clock = new FakeClock(1_700_000_000_000);
  const source = new InMemoryEventSource();
  const actions: { at: number; order: number; run: () => void }[] = [];
  let seed = 7;
  const random = (max: number) => ((seed = (seed * 1103515245 + 12345) % 2 ** 31) / 2 ** 31) * max;
  const after = (ms: number, run: () => void) => actions.push({ at: clock.now() + ms, order: actions.length, run });
  let sent = 0;

  const create = (cmd: { order: Record<string, unknown> }) =>
    new Promise<CreateResult>((resolve) => {
      sent++;
      const clOrdId = String(cmd.order.clOrdId);
      const sessionId = String(cmd.order.sessionId);
      const seq = Number(clOrdId.split('-').pop());
      const id = `O${seq}`;
      const ack = 3 + random(60);
      const received = 1_000_000 * seq;
      const times = { orderReceivedTime: received, ackTime: received + Math.round(random(9_000)), marketSendTime: received + 9_000 + Math.round(random(20_000)) };
      const order = (version: number, state: string, reason: string | null = null): TrackerEvent =>
        ({ ...orderEvent(sessionId, clOrdId, id, version, state, reason), ...times, marketAckTime: version > 1 ? times.marketSendTime + 5_000 + seq : null }) as TrackerEvent;
      const push = (ms: number, ev: TrackerEvent) => after(ms, () => source.push(ev));

      if (seq % 17 === 5) return void after(ack, () => resolve({ ok: false, status: 400, message: 'HTTP 400', body: 'orderQty' }));
      push(2 + random(70), order(1, 'UNACK')); // often before the 201
      if (seq % 23 === 8) return void after(150, () => resolve({ ok: false, status: null, message: 'timeout after 150 ms' }));
      after(ack, () => resolve({ ok: true, orderId: id }));
      if (seq % 13 === 4) return void push(90 + random(50), order(2, 'REJ', `reason ${seq}`));
      const live = 80 + random(100);
      push(live, order(2, 'LIVE'));
      if (seq % 19 === 6) return; // never ends
      const fill = live + 5 + random(900);
      push(fill, execEvent(sessionId, clOrdId, id, `${id}-F1`, 3));
      push(fill + 3, execEvent(sessionId, clOrdId, id, `${id}-F2`, 4));
      push(fill + 10, order(4, 'FILLED'));
      push(fill + 300, order(4, 'FILLED')); // redelivered
    });

  try {
    const store = new RunStore(dir);
    const engine = new RunEngine({
      clock,
      store,
      topics: TOPICS,
      eventSource: () => source,
      client: () => ({ create, close: async () => {} }) as never,
      preflight: async () => null,
      drainPollMs: 1,
    });
    const settle = () => new Promise((r) => setImmediate(r));
    const startAt = clock.now();
    const { runId } = await engine.start({ rate: RATE, durationSec: DURATION_SEC, accounts: ['A1', 'A2', 'A3'], completionTimeoutSec: 3 });
    const total = RATE * DURATION_SEC;
    while (sent < total || actions.length) {
      clock.advance(STEP_MS);
      // The generator's own timer sends what is due; the clock waits for it, so every run is the same.
      const due = Math.min(total, Math.floor((clock.now() - startAt) / (1000 / RATE)) + 1);
      while (sent < due) await new Promise((r) => setTimeout(r, 1));
      actions.sort((a, b) => a.at - b.at || a.order - b.order);
      while (actions.length && actions[0].at <= clock.now()) {
        actions.shift()!.run();
        await settle();
      }
    }
    await settle();
    clock.advance(4_000);
    await engine.idle();
    const { formatVersion: _, ...report } = (await store.get(runId))!;
    return JSON.parse(JSON.stringify(report).replaceAll(runId, 'RUN'));
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
}
