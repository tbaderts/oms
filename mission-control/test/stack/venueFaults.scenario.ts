import type { ExecutionRecord } from './support/OrderRecords';
import { scenario } from './support/scenario';

/** The venue's answer goes wrong as the scenario tells it to, through the simulator's control API (SPEC-0202). */

const MARKET = { ordType: 'MARKET', orderQty: 300 };
const oneOf = (qty: number) => (all: ExecutionRecord[]) => all.length === 1 && all[0].lastQty === qty;

scenario('answers that arrive twice count once', async (s) => {
  const order = await s.create(MARKET, { fault: 'REPEAT_ANSWERS' });
  await order.reaches({ state: 'FILLED', cumQty: 300, leavesQty: 0 });
  const stored = (await s.query(`/executions/search?orderId=${order.orderId}&size=100`)) as { content: { execId: string; lastQty: number }[] };
  expect(stored.content.reduce((sum, e) => sum + Number(e.lastQty), 0)).toBe(300);
  expect(new Set(stored.content.map((e) => e.execId)).size).toBe(stored.content.length);

  // The last repeat comes after FILLED. Here a cancel follows the repeats on their partition, so they have all been handled.
  const partly = await s.create(MARKET, { fault: 'REPEAT_ANSWERS', fillQty: 100 });
  await partly.reaches({ state: 'LIVE', cumQty: 100 });
  await partly.send({ type: 'OrderCancelRequestCmd' });
  await partly.reaches({ state: 'CXL', cumQty: 100, leavesQty: 0 });
  await partly.executions('one of 100', oneOf(100));
});

scenario('a lost fill leaves the order open and the venue refuses the cancel', async (s) => {
  const order = await s.create(MARKET, { fault: 'LOSE_FILL' });
  await order.reaches({ state: 'LIVE', cumQty: 0, leavesQty: 300 });
  await order.send({ type: 'OrderCancelRequestCmd' });
  await order.reaches({ state: 'LIVE', cancelState: 'PCXL' });
  await order.reaches({ state: 'LIVE', rejectReason: 'Too late to cancel', cumQty: 0, leavesQty: 300 });
});

scenario('a fill before its accept is redriven', async (s) => {
  const order = await s.create(MARKET, { fault: 'FILL_BEFORE_ACCEPT' });
  const [fill, accept] = await order.deadLetters(2);
  expect(fill.value).toHaveProperty('execution');
  expect(accept.value).not.toHaveProperty('execution');
  expect(await s.query(`/orders/${order.orderId}`)).toMatchObject({ state: 'UNACK', cumQty: 0 });

  // As in the runbook "A refused fact of the venue": the fill is refused again and lines up behind the accept.
  await order.redrive(fill);
  const again = (await order.deadLetters(3))[2];
  await order.redrive(accept);
  await order.reaches({ state: 'LIVE', cumQty: 0 });
  await order.redrive(again);
  await order.reaches({ state: 'FILLED', cumQty: 300, leavesQty: 0 });
  await order.executions('one of 300', oneOf(300));
});

scenario('a fill larger than the order is kept for an operator', async (s) => {
  const order = await s.create(MARKET, { fault: 'OVERFILL' });
  await order.reaches({ state: 'LIVE', cumQty: 0, leavesQty: 300 });
  await order.deadLetters(1);

  const refused = await order.trySend({ type: 'OrderCancelRequestCmd' });
  expect(refused, JSON.stringify(refused.body)).toMatchObject({ status: 409, body: { type: 'urn:oms:error:key-held' } });
  expect(await s.query(`/orders/${order.orderId}`)).toMatchObject({ state: 'LIVE', cumQty: 0 });

  await s.faults.releaseHold(order.orderId);
  await order.send({ type: 'OrderExpireCmd', text: 'The venue reported too much' }, 'ops');
  await order.reaches({ state: 'EXP', cumQty: 0, leavesQty: 0 });
});

scenario('the venue busts its fill', async (s) => {
  const order = await s.create(MARKET, { fault: 'BUST_FILL' });
  await order.reaches({ state: 'FILLED', cumQty: 300 });
  await order.reaches({ state: 'LIVE', cumQty: 0, leavesQty: 300 });
  await order.executions('a fill and its bust', (all) => all.length === 2 && all[1].execType === 'H' && all[1].execRefId === all[0].execId);
});

scenario('the venue corrects its fill', async (s) => {
  const order = await s.create(MARKET, { fault: 'CORRECT_FILL', correctedQty: 200 });
  await order.reaches({ state: 'FILLED', cumQty: 300 });
  await order.reaches({ state: 'LIVE', cumQty: 200, leavesQty: 100 });
  await order.executions('a fill and its correction to 200', (all) => all.length === 2 && all[1].execType === 'G' && all[1].execRefId === all[0].execId && all[1].lastQty === 200);
});
