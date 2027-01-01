import { scenariosOn } from '../../stack/support/scenario';
import { FakeOms } from '../../support/FakeOms';

const oms = new FakeOms();
const scenario = scenariosOn(async () => ({ stack: oms.stack(50), close: async () => {} }));

scenario('an order that never becomes live', async (s) => {
  const order = await s.create({ ordType: 'LIMIT', price: s.restingPrice, orderQty: 100 });
  oms.publish(order.orderId, 1, 'UNACK');
  await order.reaches({ state: 'LIVE' });
});

scenario('an order that is rejected', async (s) => {
  const order = await s.create({ ordType: 'LIMIT', price: s.priceOutsideCollar, orderQty: 100 });
  oms.publish(order.orderId, 1, 'REJ');
  await order.reaches({ state: 'REJ' });
});
