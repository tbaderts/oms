import React from 'react';
import { act, fireEvent, render, screen } from '@testing-library/react';
import DetailModal from './DetailModal';

// SPEC-0058 AC-5: the modal is titled by the object it shows, in the singular ("Order details").
describe('DetailModal (SPEC-0058)', () => {
  it('titles the modal by the singular object', () => {
    render(<DetailModal data={{ orderId: 'ORD-1' }} title="Order details" onClose={() => undefined} />);

    expect(screen.getByRole('heading', { level: 2 }).textContent).toBe('Order details');
    expect(screen.queryByText(/Orders Details/)).toBeNull();
  });

  it('closes from the header icon button, which has a name', () => {
    const onClose = vi.fn();
    const { container } = render(<DetailModal data={{ orderId: 'ORD-1' }} title="Order details" onClose={onClose} />);

    const close = container.querySelector('.modal-header button') as HTMLElement;
    expect(close.getAttribute('aria-label')).toBe('Close details');
    expect(close.querySelector('svg')).not.toBeNull();
    fireEvent.click(close);
    expect(onClose).toHaveBeenCalled();
  });
});

// SPEC-0059 AC-6: Escape closes the modal; other keys do not.
describe('DetailModal keyboard (SPEC-0059)', () => {
  it('Escape closes', () => {
    const onClose = vi.fn();
    render(<DetailModal data={{ orderId: 'ORD-1' }} title="Order details" onClose={onClose} />);
    expect(screen.getByRole('dialog', { name: 'Order details' }).getAttribute('aria-modal')).toBe('true');
    fireEvent.keyDown(document, { key: 'a' });
    expect(onClose).not.toHaveBeenCalled();
    fireEvent.keyDown(document, { key: 'Escape' });
    expect(onClose).toHaveBeenCalledTimes(1);
  });
});

// SPEC-0074 AC-8, AC-9: an order's details offer a History view, fetched only when selected.
const mockGetOrderEvents = vi.fn();
const mockGetOrderCommands = vi.fn();
const mockGetOrderExecutions = vi.fn();
let mockGridProps: any;

// The Executions tab's grid (SPEC-0125) is stubbed; theme/gridModules.test.tsx runs the real one.
vi.mock('ag-grid-react', () => ({
  AgGridReact: (props: any) => {
    mockGridProps = props;
    return <div data-testid="executions-grid" />;
  },
}));
vi.mock('../theme/agGridTheme', () => ({ omsGridTheme: {} }));

vi.mock('../services/OMSApiService', () => ({
  OMSApiService: {
    getInstance: async () => ({
      getOrderEvents: (...args: any[]) => mockGetOrderEvents(...args),
      getOrderCommands: (...args: any[]) => mockGetOrderCommands(...args),
      getOrderExecutions: (...args: any[]) => mockGetOrderExecutions(...args),
    }),
  },
}));

describe('DetailModal history (SPEC-0074)', () => {
  beforeEach(() => {
    mockGetOrderEvents.mockReset().mockResolvedValue([
      { orderId: 'ORD-1', version: 1, event: 'NEW_ORDER', resultingState: 'UNACK', timeStamp: '2026-11-25T09:00:00Z' },
    ]);
    mockGetOrderCommands.mockReset().mockResolvedValue([]);
  });

  it('fetches history only when the History tab is selected', async () => {
    render(<DetailModal data={{ orderId: 'ORD-1', symbol: 'AAPL' }} title="Order details" domainObject="Order" onClose={() => undefined} />);

    const details = screen.getByRole('tab', { name: 'Details' });
    const history = screen.getByRole('tab', { name: 'History' });
    expect(details.getAttribute('aria-selected')).toBe('true');
    expect(history.getAttribute('aria-selected')).toBe('false');
    expect(screen.getAllByText('AAPL')[0]).toBeVisible();
    await act(async () => undefined);
    expect(mockGetOrderEvents).not.toHaveBeenCalled();
    expect(mockGetOrderCommands).not.toHaveBeenCalled();

    fireEvent.click(history);

    expect(history.getAttribute('aria-selected')).toBe('true');
    expect(await screen.findByText('NEW_ORDER')).toBeInTheDocument();
    expect(mockGetOrderEvents).toHaveBeenCalledWith('ORD-1');
    expect(mockGetOrderCommands).toHaveBeenCalledWith('ORD-1');

    // back to Details and again to History: the loaded history is kept, not fetched again
    fireEvent.click(details);
    expect(screen.getAllByText('AAPL')[0]).toBeVisible();
    fireEvent.click(history);
    expect(await screen.findByText('NEW_ORDER')).toBeInTheDocument();
    expect(mockGetOrderEvents).toHaveBeenCalledTimes(1);
  });

  it('keeps the Details tab working when the history fails to load (AC-6)', async () => {
    mockGetOrderEvents.mockRejectedValue(new Error('Request failed with status code 503'));
    render(<DetailModal data={{ orderId: 'ORD-1', symbol: 'AAPL' }} title="Order details" domainObject="Order" onClose={() => undefined} />);

    fireEvent.click(screen.getByRole('tab', { name: 'History' }));
    expect((await screen.findByRole('alert')).textContent).toMatch(/503/);

    fireEvent.click(screen.getByRole('tab', { name: 'Details' }));
    expect(screen.getByRole('tab', { name: 'Details' }).getAttribute('aria-selected')).toBe('true');
    expect(screen.getAllByText('AAPL')[0]).toBeVisible();
    expect(screen.getByRole('alert', { hidden: true })).not.toBeVisible();
  });

  it('offers no History tab for an execution', async () => {
    render(<DetailModal data={{ execId: 'EX-1', orderId: 'ORD-1' }} title="Execution details" domainObject="Execution" onClose={() => undefined} />);

    expect(screen.queryByRole('tablist')).toBeNull();
    expect(screen.queryByRole('tab', { name: 'History' })).toBeNull();
    await act(async () => undefined);
    expect(mockGetOrderEvents).not.toHaveBeenCalled();
  });
});

// SPEC-0125: an order's details offer its executions, fetched only when the tab is selected; each
// opens its own details over the order, and Escape closes the top one first.
describe('DetailModal executions (SPEC-0125)', () => {
  const order = { orderId: 'O1', rootOrderId: 'C1', symbol: 'AAPL' };
  const fill = { id: 1, orderId: 'O1', execId: 'E-1', execType: 'F', lastQty: 100, lastPx: 170.01, transactTime: '2026-12-14T09:00:00Z' };

  beforeEach(() => {
    mockGridProps = undefined;
    mockGetOrderEvents.mockReset().mockResolvedValue([]);
    mockGetOrderCommands.mockReset().mockResolvedValue([]);
    mockGetOrderExecutions.mockReset().mockResolvedValue({
      content: [fill], page: { totalElements: 1, totalPages: 1, size: 500, number: 0 },
    });
  });

  it('order details offer Details, History and Executions; executions fetched only when selected', async () => {
    render(<DetailModal data={order} title="Order details" domainObject="Order" onClose={() => undefined} />);

    expect(screen.getAllByRole('tab').map((t) => t.textContent)).toEqual(['Details', 'History', 'Executions']);
    await act(async () => undefined);
    expect(mockGetOrderExecutions).not.toHaveBeenCalled();

    const executions = screen.getByRole('tab', { name: 'Executions' });
    fireEvent.click(executions);
    await act(async () => undefined);
    expect(executions.getAttribute('aria-selected')).toBe('true');
    expect(mockGetOrderExecutions).toHaveBeenCalledTimes(1);
    expect(mockGetOrderExecutions).toHaveBeenCalledWith(order);
    expect(screen.getByTestId('executions-grid')).toBeVisible();

    // back to Details and again to Executions: kept, not fetched again
    fireEvent.click(screen.getByRole('tab', { name: 'Details' }));
    fireEvent.click(executions);
    await act(async () => undefined);
    expect(mockGetOrderExecutions).toHaveBeenCalledTimes(1);
  });

  it("an execution's details have no tabs", async () => {
    render(<DetailModal data={fill} title="Execution details" domainObject="Execution" onClose={() => undefined} />);

    expect(screen.queryByRole('tablist')).toBeNull();
    expect(screen.queryByRole('tab', { name: 'Executions' })).toBeNull();
    await act(async () => undefined);
    expect(mockGetOrderExecutions).not.toHaveBeenCalled();
  });

  it('Escape closes the execution detail first, then the order detail', async () => {
    const onClose = vi.fn();
    render(<DetailModal data={order} title="Order details" domainObject="Order" onClose={onClose} />);
    fireEvent.click(screen.getByRole('tab', { name: 'Executions' }));
    await act(async () => undefined);
    act(() => mockGridProps.onRowClicked({ data: fill }));
    expect(screen.getByRole('dialog', { name: 'Execution details' })).toBeInTheDocument();

    fireEvent.keyDown(document, { key: 'Escape' });
    expect(screen.queryByRole('dialog', { name: 'Execution details' })).toBeNull();
    expect(screen.getByRole('dialog', { name: 'Order details' })).toBeInTheDocument();
    expect(screen.getByRole('tab', { name: 'Executions' }).getAttribute('aria-selected')).toBe('true');
    expect(onClose).not.toHaveBeenCalled();

    fireEvent.keyDown(document, { key: 'Escape' });
    expect(onClose).toHaveBeenCalledTimes(1);
  });

  it('Details still works when executions fail', async () => {
    mockGetOrderExecutions.mockReset().mockRejectedValue(new Error('Network Error'));
    render(<DetailModal data={order} title="Order details" domainObject="Order" onClose={() => undefined} />);

    fireEvent.click(screen.getByRole('tab', { name: 'Executions' }));
    expect((await screen.findByRole('alert')).textContent).toMatch(/Network Error/);
    expect(screen.getByRole('button', { name: 'Retry' })).toBeVisible();

    fireEvent.click(screen.getByRole('tab', { name: 'Details' }));
    expect(screen.getByRole('tab', { name: 'Details' }).getAttribute('aria-selected')).toBe('true');
    expect(screen.getAllByText('AAPL')[0]).toBeVisible();
    expect(screen.getByRole('alert', { hidden: true })).not.toBeVisible();
  });
});
