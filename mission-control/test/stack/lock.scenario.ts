import { scenario } from './support/scenario';

/** Another database session holds the order for longer than oms-core waits for a lock, which is 3 s (SPEC-0202). */
scenario("a locked order refuses a request and keeps the venue's answer", async (s) => {
  // The delay leaves time to take the lock, also on a busy computer.
  const order = await s.create({ ordType: 'MARKET', orderQty: 300 }, { delayMs: 10_000, fillQty: 300 });
  await order.reaches({ state: 'UNACK' });

  await s.faults.orderLocked(order.orderId, async (lock) => {
    const refused = await order.trySend({ type: 'OrderCancelRequestCmd' });
    expect(refused, JSON.stringify(refused.body)).toMatchObject({ status: 409, body: { type: 'urn:oms:error:concurrent-modification', retryable: true } });
    // Nobody else knows the order, so whoever waits now applies the venue's answer.
    await vi.waitFor(async () => expect(await lock.waiters()).toBeGreaterThan(0), { timeout: 20_000, interval: 200 });
    expect(await s.query(`/orders/${order.orderId}`)).toMatchObject({ state: 'UNACK', cumQty: 0 });
  });

  await order.reaches({ state: 'FILLED', cumQty: 300, leavesQty: 0 });
  await order.executions('one of 300', (all) => all.length === 1 && all[0].lastQty === 300);
});
