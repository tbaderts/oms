// RSocketStreamingService.test.ts - Tests for UI-to-stream filter conversion
import { Buffer } from 'buffer';
import { decodeAuthMetadata, decodeCompositeMetadata, decodeRoutes } from 'rsocket-core';
import { RSocketStreamingService, STREAM_BATCH } from './RSocketStreamingService';

/** Lets the stream request go out: it waits for the access token first (SPEC-0105). */
const flush = () => new Promise((resolve) => setTimeout(resolve, 0));
import { isRefusedFilter } from '../types/streaming';
import { FilterCondition } from '../types/types';

describe('RSocketStreamingService.convertToStreamFilter', () => {
  let service: RSocketStreamingService;

  beforeEach(() => {
    (RSocketStreamingService as any).instance = null;
    service = RSocketStreamingService.getInstance();
  });

  it('converts UI filter operations to streaming operators', () => {
    const uiFilters: FilterCondition[] = [
      { field: 'symbol', operation: '', value: 'BTCUSD' },
      { field: 'orderQty', operation: '__gte', value: 10 },
      { field: 'price', operation: '__between', value: 100, value2: 200 },
    ];

    const streamFilter = service.convertToStreamFilter(uiFilters, true);

    expect(streamFilter.logicalOperator).toBe('AND');
    expect(streamFilter.includeSnapshot).toBe(true);
    expect(streamFilter.filters).toEqual([
      { field: 'symbol', operator: 'EQ', value: 'BTCUSD' },
      { field: 'orderQty', operator: 'GTE', value: '10' },
      { field: 'price', operator: 'BETWEEN', value: '100', value2: '200' },
    ]);
  });

  // SPEC-0170: the service drops a % at either end, as the search does; the UI sends what was typed.
  it('sends LIKE values as they are', () => {
    const streamFilter = service.convertToStreamFilter([
      { field: 'symbol', operation: '__like', value: '%BTC%' },
      { field: 'symbol', operation: '__like', value: '50%' },
    ], false);

    expect(streamFilter.filters).toEqual([
      { field: 'symbol', operator: 'LIKE', value: '%BTC%' },
      { field: 'symbol', operator: 'LIKE', value: '50%' },
    ]);
    expect(streamFilter.includeSnapshot).toBe(false);
  });

  // SPEC-0170 AC-4
  it('keeps a range with only one bound, and drops one with none', () => {
    const streamFilter = service.convertToStreamFilter([
      { field: 'price', operation: '__between', value: '30', value2: '' },
      { field: 'price', operation: '__between', value: '', value2: '50' },
      { field: 'price', operation: '__between', value: '', value2: '' },
    ], true);

    expect(streamFilter.filters).toEqual([
      { field: 'price', operator: 'BETWEEN', value: '30', value2: '' },
      { field: 'price', operator: 'BETWEEN', value: '', value2: '50' },
    ]);
  });

  it('drops filters with empty field or value', () => {
    const uiFilters: FilterCondition[] = [
      { field: '', operation: '', value: 'x' },
      { field: 'symbol', operation: '', value: '' },
      { field: 'side', operation: '', value: 'BUY' },
    ];

    const streamFilter = service.convertToStreamFilter(uiFilters, true);

    expect(streamFilter.filters).toHaveLength(1);
    expect(streamFilter.filters[0].field).toBe('side');
  });

  it('returns an empty filter list for no UI filters', () => {
    const streamFilter = service.convertToStreamFilter([], true);

    expect(streamFilter.filters).toEqual([]);
    expect(streamFilter.includeSnapshot).toBe(true);
  });

  // SPEC-0175 AC-6
  it('sends One of as IN', () => {
    expect(service.convertToStreamFilter([{ field: 'state', operation: '__in', value: 'NEW,LIVE' }], true).filters)
      .toEqual([{ field: 'state', operator: 'IN', value: 'NEW,LIVE' }]);
  });

  // SPEC-0132 AC-5: Today reaches the stream as this local day's midnights, from the clock at subscribe.
  it('convertToStreamFilter sends Today as GTE and LT', () => {
    vi.useFakeTimers({ toFake: ['Date'] });
    try {
      vi.setSystemTime(new Date(2026, 11, 15, 14, 30));
      const streamFilter = service.convertToStreamFilter([
        { field: 'transactTime', operation: '__today', value: 'today' },
        { field: 'side', operation: '', value: 'BUY' },
      ], true);

      expect(streamFilter.filters).toEqual([
        { field: 'transactTime', operator: 'GTE', value: new Date(2026, 11, 15).toISOString() },
        { field: 'transactTime', operator: 'LT', value: new Date(2026, 11, 16).toISOString() },
        { field: 'side', operator: 'EQ', value: 'BUY' },
      ]);
    } finally {
      vi.useRealTimers();
    }
  });
});

describe('RSocketStreamingService.normalizeOrderEvent', () => {
  it('maps streaming order fields to grid-expected fields', () => {
    const event = {
      eventType: 'UPDATE',
      orderId: 'O-1',
      eventId: 5,
      sequenceNumber: 10,
      timestamp: '2026-08-21T00:00:00Z',
      order: {
        orderId: 'O-1',
        symbol: 'BTCUSD',
        state: 'LIVE',
      },
    } as any;

    const normalized = RSocketStreamingService.normalizeOrderEvent(event);

    expect(normalized.id).toBe('O-1');
    expect(normalized.ordStatus).toBe('LIVE');
    expect(normalized.symbol).toBe('BTCUSD');
  });
});

// SPEC-0057 AC-6: the client asks for events in bounded batches and asks for more only as it has
// processed them, so a slow blotter applies back-pressure instead of buffering without limit.
describe('RSocketStreamingService stream demand (SPEC-0057)', () => {
  let service: RSocketStreamingService;
  let requests: number[];
  let subscriber: any;
  let sentPayload: any;

  beforeEach(() => {
    (RSocketStreamingService as any).instance = null;
    service = RSocketStreamingService.getInstance(undefined, async () => 'test-token');
    requests = [];
    subscriber = null;
    (service as any).socket = {
      requestStream: (payload: any) => {
        sentPayload = JSON.parse(payload.data.toString());
        return {
          subscribe: (s: any) => {
            subscriber = s;
            s.onSubscribe({ request: (n: number) => requests.push(n), cancel: () => undefined });
          },
        };
      },
    };
  });

  const deliver = (count: number, event: object) => {
    for (let i = 0; i < count; i++) {
      subscriber.onNext({ data: Buffer.from(JSON.stringify(event)) });
    }
  };

  it.each([
    ['orders', (cb: any) => service.subscribeToOrders(service.convertToStreamFilter([], true, 2000), cb), { eventType: 'UPDATE', orderId: 'O-1' }],
    ['executions', (cb: any) => service.subscribeToExecutions(service.convertToStreamFilter([], true, 2000), cb), { eventType: 'NEW', orderId: 'O-1', execId: 'E-1' }],
  ])('requests %s in bounded batches', async (_name, subscribe: any, event) => {
    let processed = 0;
    subscribe({ onNext: () => { processed++; }, onError: () => undefined, onComplete: () => undefined });
    await flush();

    expect(requests).toEqual([STREAM_BATCH]);
    deliver(STREAM_BATCH / 2 - 1, event);
    expect(requests).toEqual([STREAM_BATCH]);
    deliver(1, event);
    expect(requests).toEqual([STREAM_BATCH, STREAM_BATCH / 2]);
    deliver(STREAM_BATCH / 2, event);
    expect(requests).toEqual([STREAM_BATCH, STREAM_BATCH / 2, STREAM_BATCH / 2]);
    expect(processed).toBe(STREAM_BATCH);
    expect(Math.max(...requests)).toBeLessThan(2147483647);
    // Never more than one batch outstanding: requested minus processed stays within it.
    expect(requests.reduce((a, b) => a + b, 0) - processed).toBeLessThanOrEqual(STREAM_BATCH);
  });

  // SPEC-0170 AC-8: the client library wraps the server's text in one for developers.
  it("reports the server's own message when a stream ends with an error", async () => {
    vi.spyOn(console, 'error').mockImplementation(() => {});
    const errors: string[] = [];
    service.subscribeToOrders(service.convertToStreamFilter([], true), {
      onNext: () => undefined, onError: (error: Error) => errors.push(error.message), onComplete: () => undefined,
    });
    await flush();
    const reason = 'Filter not accepted: orderQty LIKE "10": operator not available for this field';
    subscriber.onError(Object.assign(
      new Error(`RSocket error 0x201 (APPLICATION_ERROR): ${reason}. See error \`source\` property for details.`),
      { source: { code: 0x201, explanation: 'APPLICATION_ERROR', message: reason } }));
    subscriber.onError(new Error('The connection was closed'));

    expect(errors).toEqual([reason, 'The connection was closed']);
  });

  // SPEC-0174 AC-6
  it('passes on the code of a refusal', async () => {
    vi.spyOn(console, 'error').mockImplementation(() => {});
    const errors: any[] = [];
    service.subscribeToOrders(service.convertToStreamFilter([], true), {
      onNext: () => undefined, onError: error => errors.push(error), onComplete: () => undefined,
    });
    await flush();
    const wrapped = (code: number, message: string) => Object.assign(new Error(`RSocket error ${code}`), { source: { code, message } });
    subscriber.onError(wrapped(0x301, 'Filter not accepted: no such field'));
    subscriber.onError(wrapped(0x201, 'Too slow'));
    subscriber.onError(new Error('The connection was closed'));

    expect(errors.map(e => [e.message, e.code, isRefusedFilter(e)])).toEqual([
      ['Filter not accepted: no such field', 0x301, true],
      ['Too slow', 0x201, false],
      ['The connection was closed', undefined, false],
    ]);
  });

  it('sends the snapshot limit with the filter', async () => {
    service.subscribeToOrders(service.convertToStreamFilter([], true, 2000), {
      onNext: () => undefined, onError: () => undefined, onComplete: () => undefined,
    });
    await flush();

    expect(sentPayload).toEqual({ logicalOperator: 'AND', filters: [], includeSnapshot: true, snapshotLimit: 2000 });
  });

  it('sends no snapshot limit when none is given', () => {
    expect(service.convertToStreamFilter([], true)).not.toHaveProperty('snapshotLimit');
  });
});

// SPEC-0105 AC-7: orders.stream and executions.stream need the user's bearer token, sent in each
// request's composite metadata next to the route, fetched fresh for each subscription.
describe('RSocketStreamingService stream authentication (SPEC-0105)', () => {
  const noop = { onNext: () => undefined, onError: () => undefined, onComplete: () => undefined };

  const entries = (metadata: Buffer) => {
    const found: Record<string, Buffer> = {};
    for (const entry of decodeCompositeMetadata(metadata)) {
      found[entry.mimeType] = entry.content;
    }
    return found;
  };

  it('sends bearer auth metadata with each stream request', async () => {
    let issued = 0;
    (RSocketStreamingService as any).instance = null;
    const service = RSocketStreamingService.getInstance(undefined, async () => `token-${++issued}`);
    const sent: Buffer[] = [];
    (service as any).socket = {
      requestStream: (payload: any) => {
        sent.push(payload.metadata);
        return { subscribe: (s: any) => s.onSubscribe({ request: () => undefined, cancel: () => undefined }) };
      },
    };

    service.subscribeToOrders(service.convertToStreamFilter([], true), noop);
    service.subscribeToExecutions(service.convertToStreamFilter([], true), noop);
    await flush();

    expect(sent).toHaveLength(2);
    const routes = ['orders.stream', 'executions.stream'];
    sent.forEach((metadata, i) => {
      const found = entries(metadata);
      expect([...decodeRoutes(found['message/x.rsocket.routing.v0'])]).toEqual([routes[i]]);
      const auth = decodeAuthMetadata(found['message/x.rsocket.authentication.v0']);
      expect(auth.type.string).toBe('bearer');
      expect(auth.payload.toString()).toBe(`token-${i + 1}`);
    });
  });

  // SPEC-0174 AC-8: a token that expired during a stream is not sent again with the next try.
  it('every subscription carries a token fetched for it', async () => {
    let current = 'before-expiry';
    (RSocketStreamingService as any).instance = null;
    const service = RSocketStreamingService.getInstance(undefined, async () => current);
    const tokens: string[] = [];
    let subscriber: any = null;
    (service as any).socket = {
      requestStream: (payload: any) => {
        tokens.push(decodeAuthMetadata(entries(payload.metadata)['message/x.rsocket.authentication.v0']).payload.toString());
        return { subscribe: (s: any) => { subscriber = s; s.onSubscribe({ request: () => undefined, cancel: () => undefined }); } };
      },
    };
    vi.spyOn(console, 'error').mockImplementation(() => {});

    service.subscribeToOrders(service.convertToStreamFilter([], true), noop);
    await flush();
    subscriber.onError(new Error('Too slow'));
    current = 'after-expiry';
    service.subscribeToOrders(service.convertToStreamFilter([], true), noop);
    await flush();

    expect(tokens).toEqual(['before-expiry', 'after-expiry']);
  });

  it('reports a stream as open only when its request is sent, not while the token is fetched', async () => {
    let giveToken: (token: string) => void = () => undefined;
    (RSocketStreamingService as any).instance = null;
    const service = RSocketStreamingService.getInstance(undefined, () => new Promise(resolve => { giveToken = resolve; }));
    (service as any).socket = {
      requestStream: () => ({ subscribe: (s: any) => s.onSubscribe({ request: () => undefined, cancel: () => undefined }) }),
    };
    let opened = 0;

    service.subscribeToOrders(service.convertToStreamFilter([], false), { ...noop, onOpen: () => { opened++; } });
    await flush();
    expect(opened).toBe(0);
    giveToken('slow-token');
    await flush();
    expect(opened).toBe(1);
  });

  it('sends no request once unsubscribed while the token is fetched', async () => {
    (RSocketStreamingService as any).instance = null;
    const service = RSocketStreamingService.getInstance(undefined, async () => 'late-token');
    let requested = 0;
    (service as any).socket = { requestStream: () => { requested++; return { subscribe: () => undefined }; } };

    service.subscribeToOrders(service.convertToStreamFilter([], true), noop).unsubscribe();
    await flush();

    expect(requested).toBe(0);
  });
});

// SPEC-0071 AC-7: blotter.stream (orders and fills dressed as orders) is gone from the server, and
// nothing in oms-ui used it.
describe('RSocketStreamingService routes (SPEC-0071)', () => {
  it('offers no blotter.stream subscription', () => {
    expect((RSocketStreamingService.prototype as any).subscribeToBlotter).toBeUndefined();
  });
});
