import React from 'react';
import { act, fireEvent, render, screen } from '@testing-library/react';
import OrderExecutions, { ORDER_EXECUTION_COLUMNS } from './OrderExecutions';
import { dateTimeService } from '../services/DateTimeService';

// SPEC-0125: the order detail's Executions tab. The grid is stubbed; theme/gridModules.test.tsx
// runs the real one.
let mockGridProps: any;
vi.mock('ag-grid-react', () => ({
  AgGridReact: (props: any) => {
    mockGridProps = props;
    return <div data-testid="grid" data-rows={props.rowData?.length ?? 0} />;
  },
}));
vi.mock('../theme/agGridTheme', () => ({ omsGridTheme: {} }));

const mockGetOrderExecutions = vi.fn();
vi.mock('../services/OMSApiService', () => ({
  OMSApiService: {
    getInstance: async () => ({
      getOrderExecutions: (...args: any[]) => mockGetOrderExecutions(...args),
      getOrderEvents: async () => [],
      getOrderCommands: async () => [],
    }),
  },
}));

const order = { orderId: 'O1', rootOrderId: 'C1', symbol: 'AAPL' } as any;

const fill = (n: number, extra: object = {}) => ({
  id: n, orderId: 'O1', execId: `E-${n}`, execType: 'F', lastQty: 1000, lastPx: 170.01,
  cumQty: 1000 * n, leavesQty: 3000 - 1000 * n, avgPx: 170.01, lastMkt: 'XNAS',
  transactTime: `2026-12-14T09:00:0${n}Z`, ...extra,
});

const page = (content: object[], totalElements = content.length) =>
  ({ content, page: { totalElements, totalPages: 1, size: 500, number: 0 } });

/** The formatted text of a column's value, as the grid would show it. */
const formatted = (field: string, value: unknown) => {
  const col = ORDER_EXECUTION_COLUMNS.find((c) => c.field === field)!;
  const formatter = col.valueFormatter as (p: any) => string;
  return formatter ? formatter({ value }) : value;
};

const renderLoaded = async () => {
  render(<OrderExecutions order={order} />);
  await act(async () => undefined);
};

describe('OrderExecutions (SPEC-0125)', () => {
  beforeEach(() => {
    mockGridProps = undefined;
    mockGetOrderExecutions.mockReset();
  });

  // AC-3
  it('shows the executions in an ag-grid, oldest first, formatted like the blotters', async () => {
    const rows = [fill(1), fill(2), fill(3)];
    mockGetOrderExecutions.mockResolvedValue(page(rows));

    await renderLoaded();

    expect(mockGetOrderExecutions).toHaveBeenCalledWith(order);
    expect(mockGridProps.rowData).toEqual(rows);
    expect(mockGridProps.columnDefs.map((c: any) => c.field)).toEqual([
      'execId', 'orderId', 'execType', 'lastQty', 'lastPx', 'cumQty', 'leavesQty', 'avgPx', 'lastMkt', 'transactTime',
    ]);
    expect(mockGridProps.getRowId({ data: rows[0] })).toBe('O1|E-1');
    expect(formatted('lastQty', 1000)).toBe('1,000');
    expect(formatted('lastPx', 170.01)).toBe('170.01');
    expect(formatted('avgPx', 170)).toBe('170.00');
    expect(formatted('execType', 'F')).toBe('Trade');
    expect(mockGridProps.columnDefs.map((c: any) => c.headerName)).toEqual([
      'Exec ID', 'Order ID', 'Exec Type', 'Last Qty', 'Last Px', 'Cum Qty', 'Leaves Qty', 'Avg Px', 'Last Mkt', 'Transact Time',
    ]);
    const time = formatted('transactTime', '2026-12-14T09:00:01Z');
    expect(time).toBe(dateTimeService.formatForDisplay('2026-12-14T09:00:01Z'));
    expect(time).not.toBe('');
    expect(ORDER_EXECUTION_COLUMNS.find((c) => c.field === 'lastQty')!.type).toBe('rightAligned');
  });

  // AC-4
  it('a click or Enter on a row opens the execution detail over the order', async () => {
    mockGetOrderExecutions.mockResolvedValue(page([fill(1), fill(2)]));
    await renderLoaded();

    act(() => mockGridProps.onRowClicked({ data: fill(1) }));
    const detail = screen.getByRole('dialog', { name: 'Execution details' });
    expect(detail.textContent).toContain('E-1');
    expect(screen.getByTestId('grid')).toBeInTheDocument();

    fireEvent.click(screen.getAllByRole('button', { name: 'Close' })[0]);
    expect(screen.queryByRole('dialog', { name: 'Execution details' })).toBeNull();

    act(() => mockGridProps.onCellKeyDown({ data: fill(2), event: new KeyboardEvent('keydown', { key: 'Enter' }) }));
    expect(screen.getByRole('dialog', { name: 'Execution details' }).textContent).toContain('E-2');

    // other keys do not open anything
    fireEvent.keyDown(document, { key: 'Escape' });
    act(() => mockGridProps.onCellKeyDown({ data: fill(1), event: new KeyboardEvent('keydown', { key: 'a' }) }));
    expect(screen.queryByRole('dialog', { name: 'Execution details' })).toBeNull();
  });

  // AC-6
  it('an order without executions says so', async () => {
    mockGetOrderExecutions.mockResolvedValue(page([]));
    await renderLoaded();

    expect(screen.getByText('No executions for this order')).toBeInTheDocument();
    expect(screen.queryByTestId('grid')).toBeNull();
  });

  // AC-7
  it('a failed load shows the error and Retry reloads', async () => {
    mockGetOrderExecutions.mockRejectedValueOnce(new Error('Request failed with status code 500'));
    mockGetOrderExecutions.mockResolvedValueOnce(page([fill(1)]));
    await renderLoaded();

    expect(screen.getByRole('alert').textContent).toContain('Request failed with status code 500');
    fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
    await act(async () => undefined);

    expect(mockGetOrderExecutions).toHaveBeenCalledTimes(2);
    expect(screen.queryByRole('alert')).toBeNull();
    expect(mockGridProps.rowData).toHaveLength(1);
  });

  // AC-7 (proposal: "Retry/Refresh reloads it")
  it('Refresh reloads the executions', async () => {
    mockGetOrderExecutions.mockResolvedValueOnce(page([fill(1)]));
    mockGetOrderExecutions.mockResolvedValueOnce(page([fill(1), fill(2)]));
    await renderLoaded();
    expect(mockGridProps.rowData).toHaveLength(1);

    fireEvent.click(screen.getByRole('button', { name: 'Refresh executions' }));
    await act(async () => undefined);

    expect(mockGetOrderExecutions).toHaveBeenCalledTimes(2);
    expect(mockGridProps.rowData).toHaveLength(2);
  });

  // AC-8
  it('says when only the first 500 are shown', async () => {
    const rows = Array.from({ length: 500 }, (_, i) => fill(1, { execId: `E-${i}` }));
    mockGetOrderExecutions.mockResolvedValue(page(rows, 750));
    await renderLoaded();
    expect(screen.getByText('Showing the first 500 of 750 executions')).toBeInTheDocument();
  });

  it('has no note when every execution is shown', async () => {
    mockGetOrderExecutions.mockResolvedValue(page([fill(1), fill(2)]));
    await renderLoaded();
    expect(screen.queryByText(/Showing the first/)).toBeNull();
  });
});
