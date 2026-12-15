import React from 'react';
import { fireEvent, render, screen } from '@testing-library/react';
import App from './App';

// SPEC-0072: the Order Entry tab. The blotters and the form are stubbed; the form's own behaviour
// is tested in OrderEntry.test.tsx.

// Signed in already (SPEC-0097): these tests are not about sign-in.
vi.mock('./services/AuthService', async () => (await import('./testing/signedInAuthService')).module());
vi.mock('./components/OrderBlotter', () => ({ default: () => <div>REST orders</div> }));
vi.mock('./components/ExecutionBlotter', () => ({ default: () => <div>REST executions</div> }));
vi.mock('./components/StreamingOrderBlotter', () => ({ default: () => <div>Live orders</div> }));
vi.mock('./components/StreamingExecutionBlotter', () => ({ default: () => <div>Live executions</div> }));
vi.mock('./components/OrderEntry', () => ({ default: (props: any) => (
  <div>
    <label htmlFor="stub-symbol">Symbol</label>
    <input id="stub-symbol" />
    <button onClick={props.onShowOrders}>View in Orders</button>
  </div>
) }));
vi.mock('./services/ConfigService', () => ({
  ConfigService: {
    getConfig: async () => ({ appName: 'OMS' }),
    getFeatureFlags: () => ({ quotesEnabled: false, quoteRequestsEnabled: false, streamingEnabled: true }),
  },
  DEFAULT_FEATURE_FLAGS: { quotesEnabled: false, quoteRequestsEnabled: false, streamingEnabled: true },
}));

// A user entitled to create orders (SPEC-0130): the Order Entry tab is offered
vi.mock('./services/OMSApiService', async () => (await import('./testing/entitlements')).omsApiServiceModule());

describe('App order entry tab (SPEC-0072)', () => {
  it('shows the form, keeps its input across tabs, and leads to the Orders tab', async () => {
    render(<App />);

    fireEvent.click(await screen.findByRole('button', { name: 'Order Entry' }));
    fireEvent.change(screen.getByLabelText('Symbol'), { target: { value: 'AAPL' } });
    fireEvent.click(screen.getByRole('button', { name: 'Executions' }));
    expect(screen.getByText('Live executions')).toBeVisible();
    fireEvent.click(screen.getByRole('button', { name: 'Order Entry' }));
    expect((screen.getByLabelText('Symbol') as HTMLInputElement).value).toBe('AAPL');

    fireEvent.click(screen.getByRole('button', { name: 'View in Orders' }));
    expect(screen.getByRole('button', { name: 'Orders' })).toHaveClass('active');
    expect(screen.getByText('Live orders')).toBeVisible();
  });
});
