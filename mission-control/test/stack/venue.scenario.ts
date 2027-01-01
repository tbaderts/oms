import { scenario } from './support/scenario';

/** The venue answers as the scenario tells it to, through the simulator's control API (SPEC-0200). */

scenario('the venue rejects an order with the instructed reason', async (s) => {
  const order = await s.create({ ordType: 'MARKET', orderQty: 300 }, { rejectReason: 'no capacity' });
  await order.reaches({ state: 'REJ', rejectReason: 'no capacity', cumQty: 0, leavesQty: 0 });
});

scenario('a partly filled order is cancelled on request', async (s) => {
  const order = await s.create({ ordType: 'MARKET', orderQty: 300 }, { fillQty: 100 });
  await order.reaches({ state: 'LIVE', cumQty: 100, leavesQty: 200 });
  await order.send({ type: 'OrderCancelRequestCmd' });
  await order.reaches({ state: 'CXL', cancelState: 'CXL', cumQty: 100, leavesQty: 0 });
  await order.executions('one of 100', (all) => all.length === 1 && all[0].lastQty === 100);
});

scenario('the venue cancels the rest of a partly filled order', async (s) => {
  const order = await s.create({ ordType: 'MARKET', orderQty: 300 }, { fillQty: 100, cancelRest: true });
  await order.reaches({ state: 'LIVE', cumQty: 100, leavesQty: 200 });
  await order.reaches({ state: 'CXL', cancelState: 'CXL', cumQty: 100, leavesQty: 0 });
  await order.executions('one of 100', (all) => all.length === 1 && all[0].lastQty === 100);
});

scenario('a late answer holds up no other order', async (s) => {
  // Longer than the scenario can take, so the venue never answers: the order has expired by then.
  const late = await s.create({ ordType: 'MARKET', orderQty: 300 }, { delayMs: 60_000 });
  await late.reaches({ state: 'UNACK' });
  const other = await s.create({ ordType: 'MARKET', orderQty: 100 });
  await other.reaches({ state: 'FILLED', cumQty: 100 });

  expect(await s.query(`/orders/${late.orderId}`)).toMatchObject({ state: 'UNACK', cumQty: 0 });
  await late.send({ type: 'OrderExpireCmd', text: 'The venue did not answer' }, 'ops');
  await late.reaches({ state: 'EXP', cumQty: 0, leavesQty: 0 });
});
