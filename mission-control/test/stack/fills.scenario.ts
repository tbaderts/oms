import type { ExecutionRecord } from './support/OrderRecords';
import { scenario } from './support/scenario';

const sum = (all: ExecutionRecord[]) => all.reduce((total, e) => total + (e.lastQty ?? 0), 0);

scenario('a market order fills', async (s) => {
  const order = await s.create({ ordType: 'MARKET', orderQty: 300 });
  await order.reaches({ state: 'LIVE' });
  await order.reaches({ state: 'FILLED', orderQty: 300, cumQty: 300, leavesQty: 0 });
  await order.executions('that add up to 300', (all) => sum(all) === 300);
});

scenario('an immediate-or-cancel order that cannot trade is cancelled', async (s) => {
  const order = await s.create({ ordType: 'LIMIT', price: s.restingPrice, orderQty: 100, timeInForce: 'IMMEDIATE_OR_CANCEL' });
  await order.reaches({ state: 'CXL', cumQty: 0, leavesQty: 0 });
  // No message says that nothing was executed, so the stored executions are asked as well.
  expect(await s.query(`/executions/search?orderId=${order.orderId}`)).toMatchObject({ content: [] });
  await order.executions('none', (all) => all.length === 0);
});

scenario('a bust of a fill reopens the filled order', async (s) => {
  const order = await s.create({ ordType: 'MARKET', orderQty: 300 });
  await order.reaches({ state: 'FILLED', cumQty: 300 });
  const [fill] = await order.executions('that add up to 300', (all) => sum(all) === 300);

  await order.send({ type: 'ExecutionBustCmd', executionId: fill.execId }, 'ops');

  const quantity = fill.lastQty!;
  await order.reaches({ state: 'LIVE', orderQty: 300, cumQty: 300 - quantity, leavesQty: quantity });
  await order.executions(`with a bust of ${fill.execId}`, (all) => all.some((e) => e.execType === 'H' && e.execRefId === fill.execId));
});
