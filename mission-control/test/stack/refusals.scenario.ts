import { scenario } from './support/scenario';

scenario('the venue rejects a limit order outside its collar', async (s) => {
  const order = await s.create({ ordType: 'LIMIT', price: s.priceOutsideCollar, orderQty: 100 });
  const rejected = await order.reaches({ state: 'REJ', cumQty: 0, leavesQty: 0 });
  expect(rejected.rejectReason).toContain('outside collar');
});

scenario('a repeated client order id is refused', async (s) => {
  const fields = { ordType: 'LIMIT', price: s.restingPrice, orderQty: 100 };
  const first = await s.create(fields);
  await first.reaches({ state: 'LIVE' });

  const again = await s.tryCreate({ ...fields, clOrdId: first.clOrdId });

  expect(again.status, JSON.stringify(again.body)).toBe(400);
  expect(await s.query(`/search?clOrdId=${first.clOrdId}`)).toMatchObject({ content: [{ orderId: first.orderId }] });
  // The search above is the main proof. On Kafka, a message of the refused order would have been sent before
  // those of a later order; with several partitions it could still arrive after them.
  const later = await s.create(fields);
  await later.reaches({ state: 'LIVE' });
  expect(s.orderIdsOnKafka(first.clOrdId)).toEqual([first.orderId]);
});
