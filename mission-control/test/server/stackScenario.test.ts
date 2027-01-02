import { runScenario, type ScenarioOrder, type ScenarioRun } from '../stack/support/ScenarioRun';
import { FakeOms } from '../support/FakeOms';

const limitOrder = (s: ScenarioRun) => s.create({ ordType: 'LIMIT', price: s.restingPrice, orderQty: 100 });

/** The text a scenario fails with; an empty one when it passes. */
async function failure(oms: FakeOms, body: (s: ScenarioRun) => Promise<void>): Promise<string> {
  return runScenario(oms.stack(), 'an order rests', body).then(() => '', (e: Error) => e.message);
}

describe('A scenario of the stack suite (SPEC-0197)', () => {
  let oms: FakeOms;
  beforeEach(() => (oms = new FakeOms()));

  describe('commands', () => {
    it('creates an order of its own and sends commands for it', async () => {
      await runScenario(oms.stack(), 'x', async (s) => {
        const order = await limitOrder(s);
        oms.publish('O1', 1, 'UNACK');
        await order.reaches({ state: 'UNACK' });
        await order.send({ type: 'OrderReplaceRequestCmd', orderQty: 200 });
        await order.send({ type: 'ExecutionBustCmd', executionId: 'E1' }, 'ops');
        oms.publish('O1', 2, 'CXL');
        await order.reaches({ state: 'CXL' });
      });
      const [create, replace, bust] = oms.sent;
      expect(create).toMatchObject({ role: 'client', command: { type: 'OrderCreateCmd', order: { sessionId: 'S', clOrdId: 'C1', account: 'ACC-SMOKE', symbol: 'AAPL', side: 'BUY', price: 85, orderQty: 100 } } });
      expect(replace).toMatchObject({ role: 'client', command: { orderId: 'O1', orderQty: 200, commandId: expect.any(String) } });
      expect(bust).toMatchObject({ role: 'ops', command: { orderId: 'O1', executionId: 'E1' } });
      expect(bust.command.commandId).not.toBe(replace.command.commandId);
    });

    it('derives prices in whole cents from the quote', async () => {
      await runScenario({ ...oms.stack(), quote: 170.33 }, 'x', async (s) => {
        expect([s.restingPrice, s.otherRestingPrice, s.priceOutsideCollar]).toEqual([85.17, 102.2, 255.5]);
      });
    });

    it('fails on a refused command with the answer of oms-core', async () => {
      oms.answers.OrderCreateCmd = { status: 400, body: { message: 'Unknown account' } };
      expect(await failure(oms, async (s) => void (await limitOrder(s)))).toMatch(/"an order rests": OrderCreateCmd .*expected HTTP 201.*400.*Unknown account/);
      oms.answers = { OrderCancelRequestCmd: { status: null, body: null, error: 'timeout after 5000 ms' } };
      expect(await failure(oms, async (s) => void (await (await limitOrder(s)).send({ type: 'OrderCancelRequestCmd' })))).toMatch(/OrderCancelRequestCmd .*expected HTTP 200.*timeout after 5000 ms/);
    });

    it('returns the answer of a create that may be refused', async () => {
      oms.answers.OrderCreateCmd = { status: 400, body: { message: 'duplicate' } };
      await runScenario(oms.stack(), 'x', async (s) => {
        expect(await s.tryCreate({ clOrdId: 'C9', ordType: 'MARKET', orderQty: 1 })).toMatchObject({ status: 400 });
      });
      expect(oms.sent[0].command.order).toMatchObject({ clOrdId: 'C9' });
    });
  });

  describe('instructions to the venue (SPEC-0200)', () => {
    it('are sent before the create, for the same order', async () => {
      await runScenario(oms.stack(), 'x', async (s) => {
        await s.create({ ordType: 'MARKET', orderQty: 300 }, { fillQty: 100, cancelRest: true });
        expect(oms.instructions).toEqual([{ sessionId: 'S', clOrdId: 'C1', fillQty: 100, cancelRest: true, createsBefore: 0 }]);
        await s.create({ ordType: 'MARKET', orderQty: 300, clOrdId: 'C9' }, { delayMs: 5 });
        expect(oms.instructions[1]).toEqual({ sessionId: 'S', clOrdId: 'C9', delayMs: 5, createsBefore: 1 });
        await s.create({ ordType: 'MARKET', orderQty: 300 });
        expect(oms.instructions).toHaveLength(2);
        for (const { orderId } of s.orders) oms.publish(orderId, 1, 'REJ');
      });
    });

    it('fail the scenario before the create when the simulator refuses them', async () => {
      oms.instructionError = new Error('the exchange simulator refused the instruction');
      expect(await failure(oms, async (s) => void (await s.create({ ordType: 'MARKET', orderQty: 1 }, { fillQty: -1 })))).toContain('refused the instruction');
      expect(oms.sent).toEqual([]);
    });
  });

  describe('reaches', () => {
    it('finds a state that has passed, and takes no message twice', async () => {
      const text = await failure(oms, async (s) => {
        const order = await limitOrder(s);
        oms.publish('O1', 1, 'UNACK');
        oms.publish('O1', 2, 'LIVE');
        oms.publish('O1', 3, 'FILLED', { cumQty: 100, leavesQty: 0 });
        expect((await order.reaches({ state: 'LIVE' })).version).toBe(2);
        expect((await order.reaches({ state: 'FILLED', cumQty: 100 })).version).toBe(3);
        await order.reaches({ state: 'LIVE' });
      });
      expect(text).toContain('expected state LIVE within');
    });

    it('fails with the scenario, the expected and seen values, the order and its history', async () => {
      const text = await failure(oms, async (s) => {
        const order = await limitOrder(s);
        oms.publish('O1', 1, 'UNACK');
        oms.publish('O1', 2, 'LIVE');
        oms.publish('O1', 3, 'LIVE', { cancelState: 'PMOD' });
        oms.execution('O1', 'E1', 3, 40);
        await order.reaches({ state: 'LIVE', orderQty: 200, price: 102 });
      });
      expect(text.split('\n')).toEqual([
        'Scenario "an order rests": expected state LIVE, orderQty 200, price 102 within 0.04 s',
        'seen last: state LIVE, orderQty 100, price 85',
        'order O1 (clOrdId C1)',
        '  v1 UNACK  qty 100 @ 85  cum 0  leaves 100',
        '  v2 LIVE  qty 100 @ 85  cum 0  leaves 100',
        '  v3 LIVE PMOD  qty 100 @ 85  cum 0  leaves 100',
        '  execution E1 (v3, type F)  40 @ 170',
      ]);
    });

    it('says when no message arrived, and when some could not be decoded', async () => {
      const text = await failure(oms, async (s) => {
        const order = await limitOrder(s);
        oms.decodeErrors = 2;
        await order.reaches({ state: 'LIVE' });
      });
      expect(text).toContain('seen last: nothing');
      expect(text).toContain('order O1 (clOrdId C1)\n  no message on Kafka');
      expect(text).toContain('2 Kafka records could not be decoded');
    });

    it('keeps any other error of the body as the cause', async () => {
      const cause = new Error('boom');
      await expect(runScenario(oms.stack(), 'x', async () => Promise.reject(cause))).rejects.toMatchObject({ message: 'Scenario "x": boom', cause });
    });
  });

  describe('dead letters (SPEC-0202)', () => {
    /** An order that is finished, with this many dead letters. */
    const withDeadLetters = (count: number, body: (order: ScenarioOrder) => Promise<unknown>) =>
      failure(oms, async (s) => {
        const order = await limitOrder(s);
        oms.publish('O1', 1, 'REJ');
        for (let i = 0; i < count; i++) oms.deadLetter('O1', String(7 + i));
        await order.reaches({ state: 'REJ' });
        await body(order);
      });

    it('one that the scenario did not ask for fails it', async () => {
      const text = await withDeadLetters(1, async () => {});
      expect(text).toContain('expected 0 dead letters, seen 1');
      expect(text).toContain('  dead letter dead/0/7');
      oms = new FakeOms();
      expect(await withDeadLetters(2, (order) => order.deadLetters(1))).toContain('expected 1 dead letters, seen 2');
    });

    it('are waited for, and redriven by their position', async () => {
      expect(await withDeadLetters(2, async (order) => order.redrive((await order.deadLetters(2))[1]))).toBe('');
      expect(oms.redriven).toEqual([{ topic: 'dead', partition: 0, offset: '8' }]);
      oms = new FakeOms();
      expect(await withDeadLetters(0, (order) => order.deadLetters(1))).toContain('expected 1 dead letters within 0.04 s, seen 0');
    });

    it('a refused redrive fails the scenario', async () => {
      oms.answers.redrive = { status: 422, body: { detail: 'Redrive the earlier one first' } };
      expect(await withDeadLetters(1, async (order) => order.redrive((await order.deadLetters(1))[0]))).toMatch(/redrive was not accepted: expected HTTP 200, seen 422.*earlier one/);
    });
  });

  it('waits for executions, which come on another topic', async () => {
    await runScenario(oms.stack(5000), 'x', async (s) => {
      const order = await limitOrder(s);
      oms.publish('O1', 1, 'FILLED');
      await order.reaches({ state: 'FILLED' });
      setTimeout(() => oms.execution('O1', 'E1', 1, 100), 5);
      expect(await order.executions('one', (all) => all.length === 1)).toHaveLength(1);
    });
    const other = new FakeOms();
    expect(await failure(other, async (s) => void (await (await limitOrder(s)).executions('that add up to 100', () => false)))).toContain('expected executions that add up to 100 within');
  });

  describe('clean-up', () => {
    const expired = () => oms.sent.filter((s) => s.command.type === 'OrderExpireCmd');

    it('ends an order that is still working, also after a failure', async () => {
      await runScenario(oms.stack(), 'x', async (s) => {
        const order = await limitOrder(s);
        oms.publish('O1', 1, 'LIVE');
        await order.reaches({ state: 'LIVE' });
      });
      expect(expired()).toEqual([{ role: 'ops', command: expect.objectContaining({ orderId: 'O1' }) }]);
      await failure(oms, async (s) => {
        await limitOrder(s);
        oms.publish('O2', 1, 'UNACK');
        throw new Error('boom');
      });
      expect(expired().map((s) => s.command.orderId)).toEqual(['O1', 'O2']);
    });

    it('leaves a finished order alone', async () => {
      await runScenario(oms.stack(), 'x', async (s) => {
        const order = await limitOrder(s);
        oms.publish('O1', 1, 'REJ');
        await order.reaches({ state: 'REJ' });
      });
      expect(expired()).toEqual([]);
    });

    it('finds and ends an order whose create got no answer', async () => {
      oms.answers.OrderCreateCmd = { status: null, body: null, error: 'timeout after 15000 ms' };
      const text = await failure(oms, async (s) => {
        setTimeout(() => oms.publish('O7', 1, 'LIVE', {}, 'C1'), 5);
        await limitOrder(s);
      });
      expect(text).toContain('timeout after 15000 ms');
      expect(text).toContain('order O7 (clOrdId C1)\n  v1 LIVE');
      expect(expired().map((e) => e.command.orderId)).toEqual(['O7']);
    });

    it('does not take the first order for a second one whose create got no answer', async () => {
      const text = await failure(oms, async (s) => {
        const first = await limitOrder(s);
        oms.publish('O1', 1, 'LIVE', {}, first.clOrdId);
        oms.answers.OrderCreateCmd = { status: null, body: null, error: 'timeout after 15000 ms' };
        setTimeout(() => oms.publish('O8', 1, 'LIVE', {}, first.clOrdId), 5);
        await s.create({ clOrdId: first.clOrdId, ordType: 'MARKET', orderQty: 1 });
      });
      expect(text.match(/^order O\d/gm)).toEqual(['order O1', 'order O8']);
      expect(expired().map((e) => e.command.orderId)).toEqual(['O1', 'O8']);
    });

    it('warns when such an order cannot be found', async () => {
      oms.answers.OrderCreateCmd = { status: null, body: null, error: 'timeout after 15000 ms' };
      await failure(oms, async (s) => void (await limitOrder(s)));
      expect(oms.warnings).toEqual([expect.stringMatching(/C1.*may have been created/)]);
    });

    it('releases a held order first (SPEC-0202)', async () => {
      oms.answers.OrderExpireCmd = { status: 409, body: { type: 'urn:oms:error:key-held' } };
      await failure(oms, async (s) => {
        await limitOrder(s);
        oms.publish('O1', 1, 'LIVE');
        throw new Error('boom');
      });
      expect(oms.released).toEqual(['O1']);
      expect(expired()).toHaveLength(2);
      expect(oms.warnings).toEqual(['order O1 was held by a dead letter at the end of its scenario; the hold was released']);
    });

    it('only warns when it fails', async () => {
      oms.answers.OrderExpireCmd = { status: 403, body: { detail: 'needs oms-ops' } };
      await runScenario(oms.stack(), 'x', async (s) => {
        const order = await limitOrder(s);
        oms.publish('O1', 1, 'LIVE');
        await order.reaches({ state: 'LIVE' });
      });
      expect(oms.warnings).toEqual([expect.stringMatching(/O1.*403.*needs oms-ops/)]);
    });
  });

  describe('consistency (AC-7)', () => {
    /** An order at LIVE, version 2, then a change to what the query API, the event log or Kafka shows. */
    const after = (change: () => void) =>
      failure(oms, async (s) => {
        const order = await limitOrder(s);
        oms.publish('O1', 1, 'UNACK');
        oms.publish('O1', 2, 'LIVE');
        await order.reaches({ state: 'LIVE' });
        change();
      });

    it('passes when Kafka, the query API and the event log agree', async () => {
      expect(await after(() => {})).toBe('');
    });

    it('fails on a gap and on a wrong order of versions', async () => {
      const arriving = (versions: number[]) =>
        failure(oms, async (s) => {
          const order = await limitOrder(s);
          const id = order.orderId;
          for (const v of versions) oms.message(id, v, v === 3 ? 'LIVE' : 'UNACK');
          oms.orders.set(id, { version: 3, state: 'LIVE', orderQty: 100, price: 85, cumQty: 0, leavesQty: 100 });
          await order.reaches({ state: 'LIVE' });
        });
      expect(await arriving([1, 3])).toContain('expected versions 1, 2, 3 on Kafka in this order, seen 1, 3');
      expect(await arriving([1, 3, 2])).toContain('expected versions 1, 2, 3 on Kafka in this order, seen 1, 3, 2');
    });

    it('fails when the query API shows another state or quantity', async () => {
      expect(await after(() => Object.assign(oms.orders.get('O1')!, { state: 'FILLED', leavesQty: 0 }))).toContain('the query API shows state FILLED, leavesQty 0, the last message state LIVE, leavesQty 100');
    });

    it('fails when the query API is ahead of Kafka or has no such order', async () => {
      expect(await after(() => (oms.orders.get('O1')!.version = 3))).toContain('expected version 3 of the query API on Kafka within');
      oms = new FakeOms();
      expect(await after(() => oms.orders.clear())).toContain('the query API answered 404');
    });

    it('fails when the event log differs', async () => {
      expect(await after(() => oms.events.get('O1')!.shift())).toContain('the event log has versions 2');
      oms = new FakeOms();
      expect(await after(() => (oms.events.get('O1')![1].resultingState = 'REJ'))).toContain('the event log ends in state REJ');
    });

    it('fails when something happened after the end state', async () => {
      expect(await after(() => oms.publish('O1', 3, 'LIVE', { leavesQty: 50 }))).toContain('expected nothing after version 2, seen version 3');
    });
  });
});
