import { scenario } from './support/scenario';

scenario('a resting limit order is cancelled', async (s) => {
  const order = await s.create({ ordType: 'LIMIT', price: s.restingPrice, orderQty: 100 });
  await order.reaches({ state: 'LIVE', leavesQty: 100 });
  await order.send({ type: 'OrderCancelRequestCmd' });
  await order.reaches({ state: 'CXL', cancelState: 'CXL', cumQty: 0, leavesQty: 0 });
});

scenario('a resting limit order is replaced', async (s) => {
  const order = await s.create({ ordType: 'LIMIT', price: s.restingPrice, orderQty: 100 });
  await order.reaches({ state: 'LIVE' });
  await order.send({ type: 'OrderReplaceRequestCmd', orderQty: 200, price: s.otherRestingPrice });
  await order.reaches({ state: 'LIVE', cancelState: null, orderQty: 200, price: s.otherRestingPrice, cumQty: 0, leavesQty: 200 });
});
