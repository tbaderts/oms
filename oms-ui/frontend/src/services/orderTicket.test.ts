// orderTicket.test.ts - the order entry ticket: validation, command and answers (SPEC-0072)
import {
  newTicket,
  createClOrdIdGenerator,
  validateTicket,
  toOrderCreateCmd,
  readRefusal,
  isOwnDuplicate,
  ticketSummary,
  OrderTicket,
  TIMES_IN_FORCE,
} from './orderTicket';

const NOW = new Date('2026-11-24T10:00:00Z');

/**
 * oms-core's refusal of a repeated (sessionId, clOrdId), exactly as it sends it: CommandDispatcher
 * prefixes PersistOrderTask's reason with "Order creation failed: " (a 400 CommandResult).
 */
export const omsCoreDuplicate = (sessionId: string, clOrdId: string) =>
  `Order creation failed: Duplicate order for sessionId=${sessionId} and clOrdId=${clOrdId}`;

const limitTicket = (over: Partial<OrderTicket> = {}): OrderTicket => ({
  ...newTicket(),
  symbol: 'AAPL',
  side: 'BUY',
  ordType: 'LIMIT',
  orderQty: '100',
  price: '170.5',
  account: 'ACC-1',
  ...over,
});

describe('newTicket (SPEC-0072 AC-4)', () => {
  it('gives each ticket its own UI- clOrdId', () => {
    const a = newTicket();
    const b = newTicket();
    expect(a.clOrdId).toMatch(/^UI-/);
    expect(a.clOrdId).not.toEqual(b.clOrdId);
  });

  it('keeps symbol and account from the previous ticket when asked, with a new clOrdId', () => {
    const first = limitTicket();
    const next = newTicket({ symbol: first.symbol, account: first.account });
    expect(next.symbol).toBe('AAPL');
    expect(next.account).toBe('ACC-1');
    expect(next.clOrdId).not.toBe(first.clOrdId);
    expect(next.price).toBe('');
  });

  it('defaults to DAY and AUTO', () => {
    expect(newTicket()).toEqual(expect.objectContaining({ timeInForce: 'DAY', handlInst: 'AUTO', side: 'BUY', ordType: 'LIMIT' }));
  });
});

describe('validateTicket (SPEC-0072 AC-2)', () => {
  it('accepts a complete limit order', () => {
    expect(validateTicket(limitTicket(), NOW)).toEqual({});
  });

  it('requires symbol and account', () => {
    expect(validateTicket(limitTicket({ symbol: ' ', account: '' }), NOW)).toEqual({
      symbol: 'Symbol is required',
      account: 'Account is required',
    });
  });

  // A JavaScript number keeps 15 significant digits safely: more would be sent as a different value.
  it.each([['0'], ['-5'], ['abc'], ['1.123456789'], [''], ['1234567890.12345678'], ['9999999999.999999']])(
    'rejects quantity %s', qty => {
      expect(validateTicket(limitTicket({ orderQty: qty }), NOW).orderQty).toBeDefined();
    });

  it('accepts up to 15 significant digits', () => {
    expect(validateTicket(limitTicket({ orderQty: '1234567890.12345', price: '0.00000001' }), NOW)).toEqual({});
  });

  it('needs a price for LIMIT and STOP_LIMIT, a stop price for STOP and STOP_LIMIT', () => {
    expect(validateTicket(limitTicket({ price: '' }), NOW)).toEqual({ price: 'Price is required for LIMIT orders' });
    expect(validateTicket(limitTicket({ ordType: 'STOP', price: '', stopPx: '' }), NOW))
      .toEqual({ stopPx: 'Stop price is required for STOP orders' });
    expect(validateTicket(limitTicket({ ordType: 'STOP_LIMIT', price: '', stopPx: '' }), NOW)).toEqual({
      price: 'Price is required for STOP_LIMIT orders',
      stopPx: 'Stop price is required for STOP_LIMIT orders',
    });
    expect(validateTicket(limitTicket({ ordType: 'MARKET', price: '' }), NOW)).toEqual({});
  });

  it('rejects an expire time in the past', () => {
    expect(validateTicket(limitTicket({ expireTime: '2026-11-24T09:00' }), NOW).expireTime)
      .toBe('Expire time must be in the future');
  });

  // SPEC-0093 AC-6: GOOD_TILL_DATE replaces GOOD_TILL_CANCEL, and needs an expire time.
  it('offers GOOD_TILL_DATE, not GOOD_TILL_CANCEL', () => {
    expect(TIMES_IN_FORCE).toContain('GOOD_TILL_DATE');
    expect(TIMES_IN_FORCE).not.toContain('GOOD_TILL_CANCEL');
  });

  it('requires an expire time for GOOD_TILL_DATE', () => {
    expect(validateTicket(limitTicket({ timeInForce: 'GOOD_TILL_DATE' }), NOW))
      .toEqual({ expireTime: 'Expire time is required for Good till date' });
    expect(validateTicket(limitTicket({ timeInForce: 'GOOD_TILL_DATE', expireTime: '2026-11-30T16:00' }), NOW)).toEqual({});
  });
});

describe('toOrderCreateCmd (SPEC-0072 AC-1)', () => {
  it('maps a limit ticket to the command, omitting empty optional fields', () => {
    const ticket = limitTicket({ settlCurrency: 'USD', text: 'from the desk' });

    expect(toOrderCreateCmd(ticket, 'OMS-UI', NOW)).toEqual({
      type: 'OrderCreateCmd',
      apiVersion: '1.0.0',
      order: {
        clOrdId: ticket.clOrdId,
        sessionId: 'OMS-UI',
        sendingTime: '2026-11-24T10:00:00.000Z',
        symbol: 'AAPL',
        side: 'BUY',
        ordType: 'LIMIT',
        orderQty: 100,
        price: 170.5,
        timeInForce: 'DAY',
        handlInst: 'AUTO',
        account: 'ACC-1',
        settlCurrency: 'USD',
        text: 'from the desk',
      },
    });
  });

  it('sends no price for a market order and a stop price for a stop order', () => {
    expect(toOrderCreateCmd(limitTicket({ ordType: 'MARKET' }), 'S', NOW).order).not.toHaveProperty('price');
    const stop = toOrderCreateCmd(limitTicket({ ordType: 'STOP', price: '', stopPx: '165' }), 'S', NOW).order;
    expect(stop.stopPx).toBe(165);
    expect(stop).not.toHaveProperty('price');
  });

  it('sends the expire time as an instant and the instrument name as securityDesc', () => {
    const order = toOrderCreateCmd(
      limitTicket({ expireTime: '2026-11-25T16:00', securityDesc: 'Apple Inc.', exDestination: 'XNAS' }), 'S', NOW).order;
    expect(order.expireTime).toBe(new Date('2026-11-25T16:00').toISOString());
    expect(order.securityDesc).toBe('Apple Inc.');
    expect(order.exDestination).toBe('XNAS');
  });
});

describe('readRefusal (SPEC-0072 AC-3)', () => {
  it('maps a validation problem to the form fields', () => {
    expect(readRefusal({
      type: 'urn:oms:error:validation-failed',
      detail: 'Validation failed for one or more fields',
      errors: { 'order.price': ['must be greater than 0'], 'order.account': ['size must be between 1 and 2147483647'] },
    })).toEqual({
      message: 'Validation failed for one or more fields',
      fields: { price: 'must be greater than 0', account: 'size must be between 1 and 2147483647' },
    });
  });

  it('reads a refused command result', () => {
    expect(readRefusal({ status: 'FAILED', message: 'Limit orders must have a price' }))
      .toEqual({ message: 'Limit orders must have a price', fields: {} });
  });

  it('falls back to a generic message', () => {
    expect(readRefusal(undefined)).toEqual({ message: 'oms-core refused the order', fields: {} });
  });
});

describe('isOwnDuplicate (SPEC-0072 AC-4)', () => {
  it('recognises the refusal of this ticket\'s own clOrdId, worded as oms-core sends it', () => {
    const ticket = limitTicket();
    expect(isOwnDuplicate(omsCoreDuplicate('OMS-UI', ticket.clOrdId), ticket, 'OMS-UI')).toBe(true);
  });

  it('does not take another ticket\'s or session\'s duplicate, or another refusal, for its own', () => {
    const ticket = limitTicket();
    expect(isOwnDuplicate(omsCoreDuplicate('OMS-UI', ticket.clOrdId + 'X'), ticket, 'OMS-UI')).toBe(false);
    expect(isOwnDuplicate(omsCoreDuplicate('OTHER', ticket.clOrdId), ticket, 'OMS-UI')).toBe(false);
    expect(isOwnDuplicate('Order creation failed: Limit orders must have a price', ticket, 'OMS-UI')).toBe(false);
  });
});

describe('ticketSummary', () => {
  it('reads like an order', () => {
    expect(ticketSummary(limitTicket())).toBe('BUY 100 AAPL LIMIT 170.5 DAY for ACC-1');
    expect(ticketSummary(limitTicket({ ordType: 'MARKET' }))).toBe('BUY 100 AAPL MARKET DAY for ACC-1');
  });
});

describe('compact clOrdId (SPEC-0090)', () => {
  /** UI-, local YYMMDD, -, 8 Crockford base32 characters (no I, L, O, U). */
  const COMPACT = /^UI-\d{6}-[0-9A-HJKMNP-TV-Z]{8}$/;
  const frozen = (d: Date) => () => d;

  /** AC-1 */
  it('is UI- plus unambiguous upper-case characters, at most 20 long', () => {
    const id = newTicket().clOrdId;
    expect(id).toMatch(/^UI-[0-9A-HJKMNP-TV-Z-]+$/);
    expect(id).toMatch(COMPACT);
    expect(id.length).toBeLessThanOrEqual(20);
  });

  /** AC-2 */
  it('carries the local date after UI-', () => {
    expect(createClOrdIdGenerator(undefined, frozen(new Date(2026, 11, 3, 23, 30)))()).toMatch(/^UI-261203-/);
    expect(createClOrdIdGenerator(undefined, frozen(new Date(2027, 0, 5, 0, 1)))()).toMatch(/^UI-270105-/);
  });

  /** AC-3 */
  it('100,000 ids from one generator are distinct', () => {
    const next = createClOrdIdGenerator(undefined, frozen(new Date(2026, 11, 3)));
    const ids = Array.from({ length: 100_000 }, () => next());
    expect(new Set(ids).size).toBe(100_000);
    expect(ids.every(id => COMPACT.test(id))).toBe(true);
  });

  /** AC-3: the counter wraps inside the 40-bit space and stays 8 characters. */
  it('wraps around at the top of the id space', () => {
    const next = createClOrdIdGenerator(2 ** 40 - 1, frozen(new Date(2026, 11, 3)));
    expect(next()).toBe('UI-261203-ZZZZZZZZ');
    expect(next()).toBe('UI-261203-00000000');
  });

  /** AC-4 */
  it('two generators at the same instant share no id', () => {
    const now = frozen(new Date(2026, 11, 3, 10, 0));
    const a = createClOrdIdGenerator(undefined, now);
    const b = createClOrdIdGenerator(undefined, now);
    const fromA = new Set(Array.from({ length: 10_000 }, () => a()));
    const shared = Array.from({ length: 10_000 }, () => b()).filter(id => fromA.has(id));
    expect(shared).toEqual([]);
  });

  /** Runs `body` with globalThis.crypto replaced (jsdom 16 has none), then restores it. */
  const withCrypto = (crypto: unknown, body: () => void) => {
    const original = Object.getOwnPropertyDescriptor(globalThis, 'crypto');
    Object.defineProperty(globalThis, 'crypto', { value: crypto, configurable: true, writable: true });
    try {
      body();
    } finally {
      if (original) Object.defineProperty(globalThis, 'crypto', original);
      else delete (globalThis as { crypto?: unknown }).crypto;
    }
  };
  const stubCrypto = (bytes: number[]) => ({
    getRandomValues: vi.fn((buf: Uint8Array) => { buf.set(bytes); return buf; }),
  });

  /** AC-1, AC-3, AC-4: the Web Crypto branch every supported browser takes. */
  it('draws its base from Web Crypto when the browser has it', () => {
    const now = frozen(new Date(2026, 11, 3));
    const max = stubCrypto([0xff, 0xff, 0xff, 0xff, 0xff]);
    withCrypto(max, () => {
      const next = createClOrdIdGenerator(undefined, now);
      expect(next()).toBe('UI-261203-ZZZZZZZZ');
      expect(next()).toBe('UI-261203-00000000');
    });
    expect(max.getRandomValues).toHaveBeenCalledTimes(1);
    expect(max.getRandomValues.mock.calls[0][0]).toHaveLength(5);

    withCrypto(stubCrypto([0x01, 0x00, 0x00, 0x00, 0x2a]), () => {
      // 2^32 + 42 = 4 × 32^6 + 1 × 32 + 10
      expect(createClOrdIdGenerator(undefined, now)()).toBe('UI-261203-0400001A');
    });
  });

  /** AC-5 */
  it('works without Web Crypto', () => {
    const viaCrypto = stubCrypto([0, 0, 0, 0, 0]);
    withCrypto(viaCrypto, () => createClOrdIdGenerator()());
    expect(viaCrypto.getRandomValues).toHaveBeenCalled();

    const original = Object.getOwnPropertyDescriptor(globalThis, 'crypto');
    Object.defineProperty(globalThis, 'crypto', { value: undefined, configurable: true, writable: true });
    try {
      let id = '';
      expect(() => { id = createClOrdIdGenerator()(); }).not.toThrow();
      expect(id).toMatch(COMPACT);
    } finally {
      if (original) Object.defineProperty(globalThis, 'crypto', original);
      else delete (globalThis as { crypto?: unknown }).crypto;
    }
  });
});
