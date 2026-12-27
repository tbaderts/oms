// OMSApiService.ts - Query domain objects from OMS backend
import { ApiClient } from './ApiClient';
import { ConfigService } from './ConfigService';
import { UserEntitlements } from './entitlements';
import { resolveRelativeFilters } from './dateFilter';
import { hasValue } from './filterUtils';
import {
  FilterCondition, PageResponse, Order, Execution, OrderEventEntry, CommandLogEntry,
  OutboxState, OutboxSummary, OutboxMessagePage, OutboxMessageDetail, DeadLetterTopic, DeadLetterRecord,
  OutboxRedriveResult, CommandRedriveResult, TradableInstrument,
} from '../types/types';

/** What became of an order sent from order entry (SPEC-0072). */
export type CreateOrderOutcome =
  | { kind: 'created'; orderId: string }
  | { kind: 'refused'; status: number; body: any }
  | { kind: 'network'; message: string };

/**
 * Normalizes a paged response to the shape the UI expects ({ content, page }).
 *
 * oms-core's searches (`/api/query/search` for orders, `/api/query/executions/search` for
 * executions, SPEC-0070) return `{ content, page }` natively.
 */
function normalizePage<T>(raw: any): PageResponse<T> {
  if (!raw) {
    return { content: [], page: { totalElements: 0, totalPages: 0, size: 0, number: 0 } };
  }

  if (raw.page && Array.isArray(raw.content)) {
    return raw as PageResponse<T>;
  }

  // Unexpected shape — surface an empty page rather than crash the grid
  return { content: [], page: { totalElements: 0, totalPages: 0, size: 0, number: 0 } };
}

/** The most executions an order's Executions tab fetches (SPEC-0125). */
export const ORDER_EXECUTIONS_LIMIT = 500;

export class OMSApiService {
  private static instance: OMSApiService | null = null;
  private static initPromise: Promise<OMSApiService> | null = null;
  private apiClient: ApiClient | null = null;

  private constructor() {}

  public static async getInstance(): Promise<OMSApiService> {
    // Use a single initialization promise to prevent race conditions
    if (!OMSApiService.initPromise) {
      OMSApiService.initPromise = (async () => {
        if (!OMSApiService.instance) {
          OMSApiService.instance = new OMSApiService();
          await OMSApiService.instance.initialize();
        }
        return OMSApiService.instance;
      })();
    }
    return OMSApiService.initPromise;
  }

  private async initialize(): Promise<void> {
    const config = await ConfigService.getConfig();
    this.apiClient = new ApiClient({
      baseURL: config.apiBaseUrl,
    });
  }

  // Query orders
  public async getOrders(
    filters?: FilterCondition[],
    sort?: { field: string; direction: 'asc' | 'desc' },
    page: number = 0,
    size: number = 100
  ): Promise<PageResponse<Order>> {
    if (!this.apiClient) {
      throw new Error('API client not initialized');
    }

    const params = this.buildQueryParams(filters, sort, page, size);

    try {
      const raw = await this.apiClient.get<any>('/api/query/search', { params });
      return normalizePage<Order>(raw);
    } catch (error) {
      console.error('[OMSApiService] getOrders - Error:', error);
      throw error;
    }
  }

  // Get order by ID (uses the query search endpoint with an orderId filter,
  // since oms-core does not expose a single-order query path)
  public async getOrderById(id: string): Promise<Order | null> {
    if (!this.apiClient) {
      throw new Error('API client not initialized');
    }
    const response = await this.apiClient.get<PageResponse<Order>>('/api/query/search', {
      params: { orderId: id, size: 1 },
    });
    const page = normalizePage<Order>(response);
    return page.content.length > 0 ? page.content[0] : null;
  }

  /**
   * The order's event log, oldest first (SPEC-0074, from SPEC-0049's endpoint). A failed request
   * rejects, so the History view can show the error.
   */
  public async getOrderEvents(orderId: string): Promise<OrderEventEntry[]> {
    if (!this.apiClient) {
      throw new Error('API client not initialized');
    }
    const events = await this.apiClient.get<OrderEventEntry[] | null>(
      `/api/query/orders/${encodeURIComponent(orderId)}/events`);
    return Array.isArray(events) ? events : [];
  }

  /** The order's command log, oldest first, refused and failed commands included (SPEC-0074). */
  public async getOrderCommands(orderId: string): Promise<CommandLogEntry[]> {
    if (!this.apiClient) {
      throw new Error('API client not initialized');
    }
    const commands = await this.apiClient.get<CommandLogEntry[] | null>(
      `/api/query/orders/${encodeURIComponent(orderId)}/commands`);
    return Array.isArray(commands) ? commands : [];
  }

  /**
   * What the signed-in user may do (SPEC-0130): oms-core's answer, derived from the rules it
   * enforces. A failed request rejects; a malformed answer grants nothing.
   */
  public async getMyEntitlements(): Promise<UserEntitlements> {
    if (!this.apiClient) {
      throw new Error('API client not initialized');
    }
    const me = await this.apiClient.get<Partial<UserEntitlements> | null>('/api/query/me');
    return {
      user: typeof me?.user === 'string' ? me.user : '',
      commandTypes: Array.isArray(me?.commandTypes) ? me!.commandTypes.filter((t) => typeof t === 'string') : [],
      admin: me?.admin === true,
    };
  }

  // --- Operations (SPEC-0075): the outbox and the dead-letter topics; redrive (SPEC-0099) ---

  private client(): ApiClient {
    if (!this.apiClient) {
      throw new Error('API client not initialized');
    }
    return this.apiClient;
  }

  /** The outbox counted by state. */
  public async getOutboxSummary(): Promise<OutboxSummary> {
    return this.client().get<OutboxSummary>('/api/query/admin/outbox/summary');
  }

  /** A page of outbox messages, oldest first, of one state or of all. */
  public async getOutboxMessages(state: OutboxState | undefined, page: number, size: number): Promise<OutboxMessagePage> {
    const params = state ? { state, page, size } : { page, size };
    const raw = await this.client().get<OutboxMessagePage | null>('/api/query/admin/outbox/messages', { params });
    return raw ?? { content: [], page: { size, totalElements: 0, totalPages: 0, number: page } };
  }

  /** One outbox message with its payload; rejects with 404 when it was published meanwhile. */
  public async getOutboxMessage(id: number): Promise<OutboxMessageDetail> {
    return this.client().get<OutboxMessageDetail>(`/api/query/admin/outbox/messages/${id}`);
  }

  /** The dead-letter topics and their record counts. */
  public async getDeadLetterTopics(): Promise<DeadLetterTopic[]> {
    const topics = await this.client().get<DeadLetterTopic[] | null>('/api/query/admin/dead-letters');
    return Array.isArray(topics) ? topics : [];
  }

  /** The latest records of one dead-letter topic, newest first. */
  public async getDeadLetterRecords(topic: string, limit: number): Promise<DeadLetterRecord[]> {
    const records = await this.client().get<DeadLetterRecord[] | null>(
      `/api/query/admin/dead-letters/${encodeURIComponent(topic)}/records`, { params: { limit } });
    return Array.isArray(records) ? records : [];
  }

  /**
   * Redrives a parked (stuck) outbox message (SPEC-0099, role oms-ops): the relay publishes it, then
   * the messages held behind it. Rejects with the axios error; its `response.data` is the problem detail.
   */
  public async redriveOutboxMessage(id: number): Promise<OutboxRedriveResult> {
    return this.client().post<OutboxRedriveResult>(`/api/command/admin/outbox/messages/${id}/redrive`);
  }

  /**
   * Writes a dead-lettered command back to the command topic (SPEC-0099, role oms-ops; only records of
   * commands.oms-core.DLT). Rejects with the axios error; its `response.data` is the problem detail.
   */
  public async redriveDeadLetter(topic: string, partition: number, offset: number): Promise<CommandRedriveResult> {
    return this.client().post<CommandRedriveResult>(
      `/api/command/admin/dead-letters/${encodeURIComponent(topic)}/records/${partition}/${offset}/redrive`);
  }

  /**
   * Sends an OrderCreateCmd to oms-core (SPEC-0072). Never throws: the outcome says whether the order
   * was created, refused (with oms-core's answer, to show) or not sent at all (network), in which case
   * the same ticket, with the same clOrdId, may be sent again.
   */
  public async createOrder(command: unknown): Promise<CreateOrderOutcome> {
    if (!this.apiClient) {
      throw new Error('API client not initialized');
    }
    try {
      const result = await this.apiClient.post<{ id?: string }>('/api/command/execute', command);
      return { kind: 'created', orderId: result?.id ?? '' };
    } catch (error: any) {
      if (error?.response) {
        return { kind: 'refused', status: error.response.status, body: error.response.data };
      }
      return { kind: 'network', message: error?.message ?? 'Network error' };
    }
  }

  /**
   * Which of these symbols oms-core accepts on a new order (SPEC-0123): the active instruments of its
   * reference data. Null when oms-core cannot say (any failure); never throws. No call for no symbols.
   */
  public async tradableSymbols(symbols: string[]): Promise<Set<string> | null> {
    if (symbols.length === 0) {
      return new Set();
    }
    try {
      const instruments = await this.client().get<TradableInstrument[] | null>('/api/query/instruments', {
        params: { symbols: symbols.join(',') },
      });
      return Array.isArray(instruments) ? new Set(instruments.map(i => i.symbol)) : null;
    } catch {
      return null;
    }
  }

  /** The order with this client order id, or null (SPEC-0072: resolves a ticket's own duplicate). */
  public async findOrderByClOrdId(clOrdId: string): Promise<Order | null> {
    if (!this.apiClient) {
      throw new Error('API client not initialized');
    }
    const response = await this.apiClient.get<PageResponse<Order>>('/api/query/search', {
      params: { clOrdId, size: 1 },
    });
    const page = normalizePage<Order>(response);
    return page.content.length > 0 ? page.content[0] : null;
  }

  // Query executions
  public async getExecutions(
    filters?: FilterCondition[],
    sort?: { field: string; direction: 'asc' | 'desc' },
    page: number = 0,
    size: number = 100
  ): Promise<PageResponse<Execution>> {
    if (!this.apiClient) {
      throw new Error('API client not initialized');
    }

    const params = this.buildQueryParams(filters, sort, page, size);
    // The specified execution search over stored fills, filtered like orders (SPEC-0070)
    const raw = await this.apiClient.get<any>('/api/query/executions/search', { params });
    return normalizePage<Execution>(raw);
  }

  /**
   * The executions shown on an order's detail (SPEC-0125), newest first (SPEC-0131), at most
   * ORDER_EXECUTIONS_LIMIT: past that, the newest are the ones loaded. A root order (a client order, or a standalone market order) lists every
   * fill in its tree; a child order lists its own.
   */
  public async getOrderExecutions(order: { orderId: string; rootOrderId?: string | null }): Promise<PageResponse<Execution>> {
    const isRoot = !order.rootOrderId || order.rootOrderId === order.orderId;
    const filter = OMSApiService.equals(isRoot ? 'rootOrderId' : 'orderId', order.orderId);
    return this.getExecutions([filter], { field: 'transactTime', direction: 'desc' }, 0, ORDER_EXECUTIONS_LIMIT);
  }

  // Build query parameters from filters
  private buildQueryParams(
    filters?: FilterCondition[],
    sort?: { field: string; direction: 'asc' | 'desc' },
    page: number = 0,
    size: number = 100
  ): any {
    const params: any = {
      page,
      size,
    };

    if (sort) {
      params.sort = `${sort.field},${sort.direction.toUpperCase()}`;
    }

    if (filters) {
      // A relative Today becomes this local day's midnights, from the clock now (SPEC-0132)
      resolveRelativeFilters(filters).forEach(filter => {
        const paramKey = `${filter.field}${filter.operation}`;
        let value = filter.value;
        if (filter.operation === '__between') {
          if (!hasValue(filter.operation, filter.value, filter.value2)) return;
          // A bound that is not set leaves its side empty (SPEC-0170)
          value = `${filter.value ?? ''},${filter.value2 ?? ''}`;
        }
        // Two conditions with the same field and operator are two values of one parameter: both apply
        params[paramKey] = paramKey in params ? [params[paramKey], value].flat() : value;
      });
    }

    return params;
  }

  // Helper methods for creating filters
  public static equals(field: string, value: any): FilterCondition {
    return { field, operation: '', value };
  }

  public static like(field: string, pattern: string): FilterCondition {
    return { field, operation: '__like', value: `%${pattern}%` };
  }

  public static greaterThan(field: string, value: any): FilterCondition {
    return { field, operation: '__gt', value };
  }

  public static greaterThanOrEqual(field: string, value: any): FilterCondition {
    return { field, operation: '__gte', value };
  }

  public static lessThan(field: string, value: any): FilterCondition {
    return { field, operation: '__lt', value };
  }

  public static lessThanOrEqual(field: string, value: any): FilterCondition {
    return { field, operation: '__lte', value };
  }

  public static between(field: string, min: any, max: any): FilterCondition {
    return { field, operation: '__between', value: min, value2: max };
  }

  public static startsWith(field: string, prefix: string): FilterCondition {
    return { field, operation: '__like', value: `${prefix}%` };
  }

  public static endsWith(field: string, suffix: string): FilterCondition {
    return { field, operation: '__like', value: `%${suffix}` };
  }

  public static contains(field: string, text: string): FilterCondition {
    return { field, operation: '__like', value: `%${text}%` };
  }
}
