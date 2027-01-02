import { setTimeout as sleep } from 'node:timers/promises';
import { startSmallRun } from './support/smallRun';
import { scenario } from './support/scenario';

const OUTAGE_MS = 15_000;
/** Until every service has found the broker again and has worked off what waited. */
const RECOVERY_MS = 120_000;

/** SPEC-0202. A load run of Mission Control goes on meanwhile, so that one outage serves both. */
scenario('orders survive a broker outage', async (s) => {
  const started = await s.faults.startTimes();
  const run = await startSmallRun();

  const order = await s.faults.brokerDown(async () => {
    const down = Date.now();
    const created = await s.create({ ordType: 'MARKET', orderQty: 300 });
    expect(await s.query(`/orders/${created.orderId}`)).toMatchObject({ state: 'UNACK', cumQty: 0 });
    await sleep(OUTAGE_MS - (Date.now() - down));
    expect(s.orderIdsOnKafka(created.clOrdId)).toEqual([]);
    return created;
  });

  await order.reaches({ state: 'FILLED', cumQty: 300, leavesQty: 0 }, RECOVERY_MS);
  const summary = await run.finished;
  expect(summary).toMatchObject({ status: 'COMPLETED', sent: 20, created: 20, incomplete: [], stateCounts: { FILLED: 20 } });
  expect(await s.faults.startTimes(), 'no service was restarted').toEqual(started);
});
