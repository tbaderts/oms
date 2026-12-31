import type { Mock, MockedClass } from 'vitest';
// OMSApiService.test.ts - Tests for REST endpoint usage and page-shape normalization
import { OMSApiService, ORDER_EXECUTIONS_LIMIT } from './OMSApiService';
import { ApiClient } from './ApiClient';
import { ConfigService } from './ConfigService';

// Mock ApiClient (axios wrapper)
vi.mock('./ApiClient');
const MockedApiClient = ApiClient as MockedClass<typeof ApiClient>;

// Mock ConfigService so OMSApiService.initialize() does not hit the network
vi.mock('./ConfigService', () => ({
  ConfigService: {
    getConfig: vi.fn(),
  },
}));

const mockedGetConfig = ConfigService.getConfig as Mock;

describe('OMSApiService', () => {
  let apiService: OMSApiService;
  let mockGet: Mock;
  let mockPost: Mock;

  beforeEach(async () => {
    vi.clearAllMocks();
    mockedGetConfig.mockResolvedValue({
      appName: 'OMS Admin Tool',
      apiBaseUrl: 'http://localhost:8090',
    });
    (OMSApiService as any).instance = null;
    (OMSApiService as any).initPromise = null;

    mockGet = vi.fn();
    mockPost = vi.fn();
    MockedApiClient.mockImplementation(function () {
      return { get: mockGet, post: mockPost } as unknown as ApiClient;
    });

    apiService = await OMSApiService.getInstance();
  });

  describe('getOrders', () => {
    // SPEC-0175 AC-6
    it('sends One of as field__in', async () => {
      mockGet.mockResolvedValue({ content: [], page: { totalElements: 0, totalPages: 0, size: 100, number: 0 } });

      await apiService.getOrders([{ field: 'state', operation: '__in', value: 'NEW,LIVE' }]);

      expect(mockGet.mock.calls[0][1].params).toEqual({ page: 0, size: 100, state__in: 'NEW,LIVE' });
    });

    it('calls the /api/query/search endpoint', async () => {
      mockGet.mockResolvedValue({
        content: [{ orderId: 'O-1', symbol: 'BTCUSD' }],
        page: { totalElements: 1, totalPages: 1, size: 100, number: 0 },
      });

      await apiService.getOrders();

      expect(mockGet).toHaveBeenCalledWith('/api/query/search', expect.anything());
    });

    it('passes PagedOrderDto responses through unchanged', async () => {
      const pagedDto = {
        content: [{ orderId: 'O-1', symbol: 'BTCUSD' }],
        page: { totalElements: 1, totalPages: 1, size: 100, number: 0 },
      };
      mockGet.mockResolvedValue(pagedDto);

      const result = await apiService.getOrders();

      expect(result).toEqual(pagedDto);
    });

    it('builds filter, sort, and pagination query params', async () => {
      mockGet.mockResolvedValue({ content: [], page: { totalElements: 0, totalPages: 0, size: 0, number: 0 } });

      await apiService.getOrders(
        [{ field: 'symbol', operation: '__like', value: '%BTC%' }],
        { field: 'transactTime', direction: 'desc' },
        2,
        50
      );

      const [, config] = mockGet.mock.calls[0];
      expect(config.params).toEqual({
        page: 2,
        size: 50,
        sort: 'transactTime,DESC',
        symbol__like: '%BTC%',
      });
    });

    // SPEC-0170 AC-3, AC-4: every condition reaches the search, and a range says which bound is missing.
    it('sends both conditions with the same field and operator, and ranges with one bound', async () => {
      mockGet.mockResolvedValue({ content: [], page: { totalElements: 0, totalPages: 0, size: 0, number: 0 } });

      await apiService.getOrders([
        { field: 'symbol', operation: '__like', value: 'A' },
        { field: 'symbol', operation: '__like', value: 'B' },
        { field: 'price', operation: '__between', value: '30', value2: '' },
        { field: 'orderQty', operation: '__between', value: '', value2: '50' },
        { field: 'cashOrderQty', operation: '__between', value: '30', value2: '50' },
        { field: 'sendingTime', operation: '__between', value: '', value2: undefined },
      ]);

      expect(mockGet.mock.calls[0][1].params).toEqual({
        page: 0, size: 100,
        symbol__like: ['A', 'B'],
        price__between: '30,',
        orderQty__between: ',50',
        cashOrderQty__between: '30,50',
      });
    });

    // SPEC-0132 AC-5, AC-6: the Filter Builder's Today goes out as that local day's two midnights,
    // worked out from the clock when the request is sent; the relative operator never leaves the UI.
    describe('a Today filter', () => {
      const today = { field: 'transactTime', operation: '__today', value: 'today' };
      const midnight = (y: number, m: number, d: number) => new Date(y, m - 1, d).toISOString();
      const paramsOfLastCall = () => mockGet.mock.calls[mockGet.mock.calls.length - 1][1].params;

      beforeEach(() => {
        vi.useFakeTimers({ toFake: ['Date'] });
        mockGet.mockResolvedValue({ content: [], page: { totalElements: 0, totalPages: 0, size: 0, number: 0 } });
      });
      afterEach(() => vi.useRealTimers());

      it("getOrders sends a Today filter as the local day's bounds", async () => {
        vi.setSystemTime(new Date(2026, 11, 15, 14, 30));

        await apiService.getOrders([today, { field: 'symbol', operation: '__like', value: '%AAP%' }]);

        const params = paramsOfLastCall();
        expect(params.transactTime__gte).toBe(midnight(2026, 12, 15));
        expect(params.transactTime__lt).toBe(midnight(2026, 12, 16));
        expect(params.symbol__like).toBe('%AAP%');
        expect(params).not.toHaveProperty('transactTime__today');
      });

      it('a restored Today filter means the day it is sent', async () => {
        vi.setSystemTime(new Date(2026, 11, 15, 9, 0));
        await apiService.getExecutions([today]);
        expect(paramsOfLastCall().transactTime__gte).toBe(midnight(2026, 12, 15));

        vi.setSystemTime(new Date(2026, 11, 16, 9, 0));
        await apiService.getExecutions([today]);
        expect(paramsOfLastCall().transactTime__gte).toBe(midnight(2026, 12, 16));
        expect(paramsOfLastCall().transactTime__lt).toBe(midnight(2026, 12, 17));
      });
    });
  });

  // SPEC-0070 AC-6: the REST execution blotter reads the specified execution search, with its
  // filters in the order search's language, and shows the content of the paged response.
  describe('getExecutions', () => {
    it('calls the execution search with the filters, paging and sort', async () => {
      mockGet.mockResolvedValue({
        content: [{ id: 7, execId: 'E-1', orderId: 'O-1', symbol: 'AAPL' }],
        page: { totalElements: 42, totalPages: 9, size: 5, number: 1 },
      });

      const result = await apiService.getExecutions(
        [OMSApiService.like('symbol', 'AA'), OMSApiService.greaterThanOrEqual('lastQty', 10)],
        { field: 'transactTime', direction: 'desc' },
        1,
        5
      );

      expect(mockGet).toHaveBeenCalledWith('/api/query/executions/search', {
        params: { page: 1, size: 5, sort: 'transactTime,DESC', symbol__like: '%AA%', lastQty__gte: 10 },
      });
      expect(result.content).toEqual([{ id: 7, execId: 'E-1', orderId: 'O-1', symbol: 'AAPL' }]);
      expect(result.page).toEqual({ totalElements: 42, totalPages: 9, size: 5, number: 1 });
    });

    it('no longer calls the retired /api/executions', async () => {
      mockGet.mockResolvedValue({ content: [], page: { totalElements: 0, totalPages: 0, size: 100, number: 0 } });

      await apiService.getExecutions();

      expect(mockGet).not.toHaveBeenCalledWith('/api/executions', expect.anything());
    });
  });

  // SPEC-0125 AC-2: an order's Executions tab lists a child order's own fills, and every fill
  // under a root order, newest first (SPEC-0131), at most ORDER_EXECUTIONS_LIMIT.
  describe('getOrderExecutions', () => {
    const empty = { content: [], page: { totalElements: 0, totalPages: 0, size: 500, number: 0 } };
    const paging = { page: 0, size: ORDER_EXECUTIONS_LIMIT, sort: 'transactTime,DESC' };

    it('getOrderExecutions filters a child order by orderId and a root order by rootOrderId', async () => {
      mockGet.mockResolvedValue(empty);

      await apiService.getOrderExecutions({ orderId: 'O1', rootOrderId: 'C1' });
      await apiService.getOrderExecutions({ orderId: 'C1', rootOrderId: 'C1' });
      await apiService.getOrderExecutions({ orderId: 'C2' });
      await apiService.getOrderExecutions({ orderId: 'C3', rootOrderId: null });

      expect(ORDER_EXECUTIONS_LIMIT).toBe(500);
      expect(mockGet.mock.calls).toEqual([
        ['/api/query/executions/search', { params: { ...paging, orderId: 'O1' } }],
        ['/api/query/executions/search', { params: { ...paging, rootOrderId: 'C1' } }],
        ['/api/query/executions/search', { params: { ...paging, rootOrderId: 'C2' } }],
        ['/api/query/executions/search', { params: { ...paging, rootOrderId: 'C3' } }],
      ]);
    });
  });

  // SPEC-0072 AC-1, AC-3: order entry sends one command and reads oms-core's answer.
  describe('createOrder', () => {
    const cmd = { type: 'OrderCreateCmd', apiVersion: '1.0.0', order: { clOrdId: 'UI-1' } };

    it('posts the command and returns the new order id', async () => {
      mockPost.mockResolvedValue({ id: 'ORD-9', status: 'SUCCESS', orderVersion: 1 });

      expect(await apiService.createOrder(cmd)).toEqual({ kind: 'created', orderId: 'ORD-9' });
      expect(mockPost).toHaveBeenCalledTimes(1);
      expect(mockPost).toHaveBeenCalledWith('/api/command/execute', cmd);
    });

    it('returns the refusal of oms-core with its body', async () => {
      const body = { status: 'FAILED', message: 'Limit orders must have a price' };
      mockPost.mockRejectedValue({ response: { status: 400, data: body } });

      expect(await apiService.createOrder(cmd)).toEqual({ kind: 'refused', status: 400, body });
    });

    it('reports a network failure separately, so the same ticket can be retried', async () => {
      mockPost.mockRejectedValue(new Error('Network Error'));

      expect(await apiService.createOrder(cmd)).toEqual({ kind: 'network', message: 'Network Error' });
    });
  });

  // SPEC-0072 AC-4: an order created by an earlier attempt of the same ticket is found by its clOrdId.
  describe('findOrderByClOrdId', () => {
    it('searches by clOrdId', async () => {
      mockGet.mockResolvedValue({ content: [{ orderId: 'ORD-9', clOrdId: 'UI-1' }], page: { totalElements: 1, totalPages: 1, size: 1, number: 0 } });

      expect(await apiService.findOrderByClOrdId('UI-1')).toEqual({ orderId: 'ORD-9', clOrdId: 'UI-1' });
      expect(mockGet).toHaveBeenCalledWith('/api/query/search', { params: { clOrdId: 'UI-1', size: 1 } });
    });
  });

  describe('getOrderById', () => {
    it('queries via /api/query/search with an orderId filter', async () => {
      mockGet.mockResolvedValue({
        content: [{ orderId: 'O-1', symbol: 'BTCUSD' }],
        page: { totalElements: 1, totalPages: 1, size: 1, number: 0 },
      });

      const order = await apiService.getOrderById('O-1');

      expect(mockGet).toHaveBeenCalledWith('/api/query/search', {
        params: { orderId: 'O-1', size: 1 },
      });
      expect(order).toEqual({ orderId: 'O-1', symbol: 'BTCUSD' });
    });

    it('returns null when no order matches', async () => {
      mockGet.mockResolvedValue({
        content: [],
        page: { totalElements: 0, totalPages: 0, size: 1, number: 0 },
      });

      const order = await apiService.getOrderById('missing');

      expect(order).toBeNull();
    });
  });

  // SPEC-0074 AC-1: the order history comes from the two existing per-order query endpoints.
  describe('order history (SPEC-0074)', () => {
    it('getOrderEvents calls the events endpoint with the encoded order id', async () => {
      mockGet.mockResolvedValue([{ orderId: 'ORD 1/x', version: 1, event: 'NEW_ORDER' }]);

      const events = await apiService.getOrderEvents('ORD 1/x');

      expect(mockGet).toHaveBeenCalledWith('/api/query/orders/ORD%201%2Fx/events');
      expect(events).toEqual([{ orderId: 'ORD 1/x', version: 1, event: 'NEW_ORDER' }]);
    });

    it('getOrderCommands calls the commands endpoint with the encoded order id', async () => {
      mockGet.mockResolvedValue([{ type: 'OrderCreateCmd', outcome: 'APPLIED', orderVersion: 1 }]);

      const commands = await apiService.getOrderCommands('ORD-1');

      expect(mockGet).toHaveBeenCalledWith('/api/query/orders/ORD-1/commands');
      expect(commands).toEqual([{ type: 'OrderCreateCmd', outcome: 'APPLIED', orderVersion: 1 }]);
    });

    it('answers an empty list for a null body', async () => {
      mockGet.mockResolvedValue(null);

      expect(await apiService.getOrderEvents('ORD-1')).toEqual([]);
      expect(await apiService.getOrderCommands('ORD-1')).toEqual([]);
    });

    it('lets a failed request reject, so the view can show it', async () => {
      mockGet.mockRejectedValue(new Error('Request failed with status code 500'));

      await expect(apiService.getOrderEvents('ORD-1')).rejects.toThrow('500');
    });
  });

  // SPEC-0075: the operator API - outbox and dead letters.
  describe('operations (SPEC-0075)', () => {
    it('getOutboxSummary calls the summary endpoint', async () => {
      mockGet.mockResolvedValue({ pending: 1, stuck: 2, held: 3, maxAttempts: 10 });

      expect(await apiService.getOutboxSummary()).toEqual({ pending: 1, stuck: 2, held: 3, maxAttempts: 10 });
      expect(mockGet).toHaveBeenCalledWith('/api/query/admin/outbox/summary');
    });

    it('getOutboxMessages passes state, page and size, and leaves out an absent state', async () => {
      mockGet.mockResolvedValue({ content: [], page: { size: 50, totalElements: 0, totalPages: 0, number: 0 } });

      await apiService.getOutboxMessages('STUCK', 2, 25);
      expect(mockGet).toHaveBeenCalledWith('/api/query/admin/outbox/messages', { params: { state: 'STUCK', page: 2, size: 25 } });

      await apiService.getOutboxMessages(undefined, 0, 50);
      expect(mockGet).toHaveBeenLastCalledWith('/api/query/admin/outbox/messages', { params: { page: 0, size: 50 } });
    });

    it('getOutboxMessage calls the message endpoint', async () => {
      mockGet.mockResolvedValue({ id: 7, state: 'STUCK' });

      expect(await apiService.getOutboxMessage(7)).toEqual({ id: 7, state: 'STUCK' });
      expect(mockGet).toHaveBeenCalledWith('/api/query/admin/outbox/messages/7');
    });

    it('getDeadLetterTopics calls the topics endpoint; a null body is no topics', async () => {
      mockGet.mockResolvedValue(null);

      expect(await apiService.getDeadLetterTopics()).toEqual([]);
      expect(mockGet).toHaveBeenCalledWith('/api/query/admin/dead-letters');
    });

    it('getDeadLetterRecords calls the records endpoint with the encoded topic and limit', async () => {
      mockGet.mockResolvedValue([{ topic: 'commands.DLT', offset: 4 }]);

      expect(await apiService.getDeadLetterRecords('commands.DLT', 50)).toEqual([{ topic: 'commands.DLT', offset: 4 }]);
      expect(mockGet).toHaveBeenCalledWith('/api/query/admin/dead-letters/commands.DLT/records', { params: { limit: 50 } });
    });

    it('posts the redrive endpoints', async () => {
      mockPost.mockResolvedValueOnce({ outboxId: 7, topic: 'orders', messageKey: 'O-1', orderVersion: 2, heldBehind: 1 });
      expect(await apiService.redriveOutboxMessage(7)).toEqual(
        { outboxId: 7, topic: 'orders', messageKey: 'O-1', orderVersion: 2, heldBehind: 1 });
      expect(mockPost).toHaveBeenCalledWith('/api/command/admin/outbox/messages/7/redrive');

      const written = { deadLetterTopic: 'commands.oms-core.DLT', deadLetterPartition: 1, deadLetterOffset: 17,
        topic: 'commands', partition: 3, offset: 99, key: 'O-1' };
      mockPost.mockResolvedValueOnce(written);
      expect(await apiService.redriveDeadLetter('commands.oms-core.DLT', 1, 17)).toEqual(written);
      expect(mockPost).toHaveBeenLastCalledWith(
        '/api/command/admin/dead-letters/commands.oms-core.DLT/records/1/17/redrive');

      await apiService.redriveDeadLetter('a/b.DLT', 0, 0).catch(() => undefined);
      expect(mockPost).toHaveBeenLastCalledWith('/api/command/admin/dead-letters/a%2Fb.DLT/records/0/0/redrive');
    });

    it('rejects a refused redrive with the error', async () => {
      const refused = { response: { status: 409, data: { title: 'Not Parked' } } };
      mockPost.mockRejectedValueOnce(refused);
      await expect(apiService.redriveOutboxMessage(5)).rejects.toBe(refused);
    });
  });

  /** SPEC-0123 AC-6: which lookup results oms-core accepts on a new order. */
  // SPEC-0130: what the signed-in user may do, as oms-core serves it
  describe('getMyEntitlements', () => {
    it('reads /api/query/me', async () => {
      const me = { user: 'ops-1', commandTypes: ['ExecutionBustCmd'], admin: true };
      mockGet.mockResolvedValue(me);

      await expect(apiService.getMyEntitlements()).resolves.toEqual(me);
      expect(mockGet).toHaveBeenCalledWith('/api/query/me');
    });

    it('rejects when the request fails, and a malformed answer grants nothing', async () => {
      mockGet.mockRejectedValueOnce(new Error('Request failed with status code 404'));
      await expect(apiService.getMyEntitlements()).rejects.toThrow('404');

      mockGet.mockResolvedValueOnce({ user: 'x', commandTypes: 'OrderCreateCmd', admin: 'yes' });
      await expect(apiService.getMyEntitlements()).resolves.toEqual({ user: 'x', commandTypes: [], admin: false });
    });
  });

  describe('tradableSymbols', () => {
    it('asks /api/query/instruments for the symbols and returns the tradable ones', async () => {
      mockGet.mockResolvedValue([{ symbol: 'AAPL', name: 'Apple Inc' }]);

      const result = await apiService.tradableSymbols(['AAPL', 'ZZZZ']);

      expect(mockGet).toHaveBeenCalledWith('/api/query/instruments', { params: { symbols: 'AAPL,ZZZZ' } });
      expect(result).toEqual(new Set(['AAPL']));
    });

    it('returns null when the call fails', async () => {
      mockGet.mockRejectedValue(Object.assign(new Error('Request failed'), { response: { status: 503 } }));

      expect(await apiService.tradableSymbols(['AAPL'])).toBeNull();
    });

    it('returns null for an answer that is not a list', async () => {
      mockGet.mockResolvedValue(null);

      expect(await apiService.tradableSymbols(['AAPL'])).toBeNull();
    });

    it('answers an empty set for no symbols without a call', async () => {
      expect(await apiService.tradableSymbols([])).toEqual(new Set());
      expect(mockGet).not.toHaveBeenCalled();
    });
  });
});
