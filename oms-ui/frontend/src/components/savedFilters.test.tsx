// savedFilters.test.tsx - A filter is kept whole over a reload, and between Live and History (SPEC-0171).
// The state service and the browser's storage are the real ones.
import React from 'react';
import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { BlotterStateService } from '../services/BlotterStateService';
import { FilterCondition } from '../types/types';
import Blotter from './Blotter';
import StreamingBlotter from './StreamingBlotter';

vi.mock('ag-grid-react', () => ({ AgGridReact: () => null }));
vi.mock('../theme/agGridTheme', () => ({ omsGridTheme: {} }));

// The Filter Builder is stubbed: the tests apply a filter with what the blotter hands it.
let mockBuilder: { currentFilters: any[]; onApply: (filters: any[]) => void } | null = null;
vi.mock('./FilterBuilder', () => ({ default: (props: any) => { mockBuilder = props; return null; } }));

// Plain variables, not vi.fn: mocks are reset before each test (mockReset in vite.config.mts).
let mockQueries: Array<{ filters: any[]; page: number }> = [];
vi.mock('../services/OMSApiService', () => ({
  OMSApiService: {
    getInstance: async () => ({
      getOrders: async (filters: any[], _sort: any, page: number) => {
        mockQueries.push({ filters, page });
        return { content: [], page: { totalElements: 900, totalPages: 9, size: 100, number: page } };
      },
    }),
  },
}));
let mockStreams: any[][] = [];
const mockStreamingService = {
  addConnectionStateListener: () => undefined,
  removeConnectionStateListener: () => undefined,
  getConnectionState: () => 'connected',
  connect: async () => undefined,
  disconnect: () => undefined,
  convertToStreamFilter: (filters: any[]) => { mockStreams.push(filters); return { filters: [] }; },
  subscribeToOrders: () => ({ unsubscribe: () => undefined, isActive: () => true }),
};
vi.mock('../services/RSocketStreamingService', () => ({
  RSocketStreamingService: { getInstance: () => mockStreamingService },
}));
vi.mock('../services/ConfigService', () => ({
  ConfigService: { getConfig: async () => ({ streamingUrl: 'ws://test', maxStreamingRows: 100 }) },
  DEFAULT_STREAMING_URL: 'ws://test',
  DEFAULT_MAX_STREAMING_ROWS: 100,
  getMaxStreamingRows: () => 100,
}));
vi.mock('../services/MetamodelService', () => ({
  MetamodelService: {
    getInstance: () => ({
      getMetamodelAsync: async () => undefined,
      getMetamodel: () => ({ displayName: 'Orders', defaultColumns: ['orderId'], fields: [], primaryKey: 'id' }),
      getFilterableFields: () => [],
    }),
  },
}));
let mockColumns: string[] = [];
vi.mock('../services/ColumnConfigService', () => ({
  ColumnConfigService: { getInstance: () => ({ getColumnConfig: (_d: string, columns: string[]) => { mockColumns = columns; return []; } }) },
}));

const KEY = 'oms.blotter.state.Order';
const range = (value: string, value2: string): FilterCondition => ({ field: 'price', operation: '__between', value, value2 });

/** Both blotters as the application holds them: mounted, one of them shown. */
const Both = ({ shown }: { shown: 'live' | 'history' }) => (
  <>
    <StreamingBlotter domainObject="Order" active={shown === 'live'} />
    <Blotter domainObject="Order" active={shown === 'history'} />
  </>
);

/** Lets promises and timers of a render settle, so that "no further load" means something. */
const settle = () => act(async () => { await new Promise(resolve => setTimeout(resolve, 50)); });
const apply = async (filters: FilterCondition[]) => {
  fireEvent.keyDown(document, { key: 'f' });
  await waitFor(() => expect(mockBuilder).not.toBeNull());
  act(() => mockBuilder!.onApply(filters));
  mockBuilder = null;
  await settle();
};
/** What a page reload leaves: the browser's storage only. */
const reload = () => {
  cleanup();
  (BlotterStateService as any).instance = null;
  mockQueries = [];
  mockStreams = [];
  mockBuilder = null;
};
const lastQuery = () => mockQueries[mockQueries.length - 1];
const lastStream = () => mockStreams[mockStreams.length - 1];

beforeEach(() => {
  localStorage.clear();
  mockColumns = [];
  reload();
});

describe('a saved filter (SPEC-0171)', () => {
  // AC-1
  it('a reload sends the same query from both blotters', async () => {
    const filters: FilterCondition[] = [
      range('30', '50'),
      { field: 'orderQty', operation: '__between', value: '', value2: '900' },
      { field: 'transactTime', operation: '__today', value: 'today' },
      { field: 'side', operation: '', value: 'BUY' },
    ];
    render(<Blotter domainObject="Order" />);
    await waitFor(() => expect(mockQueries).toHaveLength(1));
    await apply(filters);
    expect(lastQuery().filters).toEqual(filters);

    reload();
    render(<Both shown="history" />);
    await waitFor(() => expect(mockQueries.length && mockStreams.length).toBeGreaterThan(0));
    await settle();
    expect(mockQueries).toEqual([{ filters, page: 0 }]);
    expect(mockStreams).toEqual([filters]);
  });

  // AC-2
  it('both rules are sent after a reload', async () => {
    const both = ['A', 'B'].map(value => ({ field: 'symbol', operation: '__like', value }));
    render(<StreamingBlotter domainObject="Order" />);
    await waitFor(() => expect(mockStreams).toHaveLength(1));
    await apply(both);

    reload();
    render(<Both shown="live" />);
    await waitFor(() => expect(mockQueries.length && mockStreams.length).toBeGreaterThan(0));
    expect(lastQuery().filters).toEqual(both);
    expect(lastStream()).toEqual(both);
  });

  // AC-3
  it('a changed upper bound reaches the other blotter once', async () => {
    const { rerender } = render(<Both shown="live" />);
    await waitFor(() => expect(mockQueries.length && mockStreams.length).toBeGreaterThan(0));
    await settle();
    await apply([range('30', '50')]);

    // Live to History: loaded once, also from a later page.
    rerender(<Both shown="history" />);
    await settle();
    fireEvent.click(screen.getByRole('button', { name: 'Last' }));
    await settle();
    expect(lastQuery()).toEqual({ filters: [range('30', '50')], page: 8 });
    rerender(<Both shown="live" />);
    await settle();
    await apply([range('30', '70')]);
    mockQueries = [];
    rerender(<Both shown="history" />);
    await settle();
    expect(mockQueries).toEqual([{ filters: [range('30', '70')], page: 0 }]);

    // History to Live: one new subscription.
    await apply([range('30', '90')]);
    mockStreams = [];
    rerender(<Both shown="live" />);
    await settle();
    expect(mockStreams).toEqual([[range('30', '90')]]);

    // Shown again without a change: neither loads.
    mockQueries = [];
    mockStreams = [];
    rerender(<Both shown="history" />);
    await settle();
    rerender(<Both shown="live" />);
    await settle();
    expect(mockQueries).toEqual([]);
    expect(mockStreams).toEqual([]);
  });

  // SPEC-0175 AC-6
  it('a list of values goes from Live to History and back, and over a reload', async () => {
    const list = (value: string): FilterCondition[] => [{ field: 'state', operation: '__in', value }];
    const { rerender } = render(<Both shown="live" />);
    await waitFor(() => expect(mockQueries.length && mockStreams.length).toBeGreaterThan(0));
    await settle();
    await apply(list('NEW,LIVE'));
    rerender(<Both shown="history" />);
    await settle();
    expect(lastQuery().filters).toEqual(list('NEW,LIVE'));
    await apply(list('NEW,UNACK,LIVE'));
    rerender(<Both shown="live" />);
    await settle();
    expect(lastStream()).toEqual(list('NEW,UNACK,LIVE'));

    reload();
    render(<Both shown="history" />);
    await waitFor(() => expect(mockQueries.length && mockStreams.length).toBeGreaterThan(0));
    expect([lastQuery().filters, lastStream()]).toEqual([list('NEW,UNACK,LIVE'), list('NEW,UNACK,LIVE')]);
  });

  // Page 9 of the old result may not exist in the new one.
  it('a filter changed in Live opens History on its first page after a reload', async () => {
    const { rerender } = render(<Both shown="history" />);
    await waitFor(() => expect(mockQueries).toHaveLength(1));
    await settle();
    fireEvent.click(screen.getByRole('button', { name: 'Last' }));
    await settle();
    expect(lastQuery().page).toBe(8);
    rerender(<Both shown="live" />);
    await settle();
    expect(JSON.parse(localStorage.getItem(KEY)!).currentPage).toBe(9);
    await apply([range('30', '70')]);

    reload();
    render(<Blotter domainObject="Order" />);
    await waitFor(() => expect(mockQueries).toHaveLength(1));
    expect(lastQuery()).toEqual({ filters: [range('30', '70')], page: 0 });
  });

  // AC-5
  it.each([['live'], ['history']] as const)('damaged state: %s opens without a filter and keeps the columns', async shown => {
    localStorage.setItem(KEY, JSON.stringify({
      filters: {}, filterRules: [{ field: 'side', operation: '', value: 'BUY' }, null],
      visibleColumns: ['orderId', 'side'], sortModel: null, pageSize: 100, currentPage: 1,
    }));
    render(shown === 'live' ? <StreamingBlotter domainObject="Order" /> : <Blotter domainObject="Order" />);
    await waitFor(() => expect(mockQueries.length + mockStreams.length).toBeGreaterThan(0));

    expect(shown === 'live' ? lastStream() : lastQuery().filters).toEqual([]);
    expect(mockColumns).toEqual(['orderId', 'side']);
    expect(document.querySelector('.error-message, .blotter-error, [role="alert"]')).toBeNull();
  });

  it.each([['live'], ['history']] as const)('damaged columns: %s opens with the default ones and keeps the filter', async shown => {
    const filters = [range('30', '50')];
    localStorage.setItem(KEY, JSON.stringify({
      filters: {}, filterRules: filters, visibleColumns: ['side', 7], sortModel: [], pageSize: 100, currentPage: 3,
    }));
    render(shown === 'live' ? <StreamingBlotter domainObject="Order" /> : <Blotter domainObject="Order" />);
    await waitFor(() => expect(mockQueries.length + mockStreams.length).toBeGreaterThan(0));
    await settle();

    if (shown === 'live') expect(mockStreams).toEqual([filters]);
    else expect(mockQueries).toEqual([{ filters, page: 2 }]);
    expect(mockColumns).toEqual(['orderId']);
    expect(JSON.parse(localStorage.getItem(KEY)!).filterRules).toEqual(filters);
  });

  it('the filter reaches the other blotter also when no column is shown', async () => {
    const state = BlotterStateService.getInstance();
    const { rerender } = render(<Both shown="live" />);
    await waitFor(() => expect(mockQueries.length && mockStreams.length).toBeGreaterThan(0));
    await settle();
    const save = (filters: FilterCondition[]) =>
      state.saveState('Order', { filters, visibleColumns: [], sortModel: [], pageSize: 100, currentPage: 1 });

    save([range('30', '50')]);
    rerender(<Both shown="history" />);
    await settle();
    expect(lastQuery().filters).toEqual([range('30', '50')]);
    save([range('30', '70')]);
    rerender(<Both shown="live" />);
    await settle();
    expect(lastStream()).toEqual([range('30', '70')]);
  });
});
