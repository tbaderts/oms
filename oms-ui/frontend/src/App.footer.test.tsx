import React from 'react';
import { render, screen, waitFor } from '@testing-library/react';
import App from './App';

// SPEC-0058 AC-6: the footer shows the current year from the clock, not a hard-coded one.
// Signed in already (SPEC-0097): these tests are not about sign-in.
vi.mock('./services/AuthService', async () => (await import('./testing/signedInAuthService')).module());
vi.mock('./services/OMSApiService', async () => (await import('./testing/entitlements')).omsApiServiceModule());
vi.mock('./components/OrderBlotter', () => ({ default: () => null }));
vi.mock('./components/ExecutionBlotter', () => ({ default: () => null }));
vi.mock('./components/StreamingOrderBlotter', () => ({ default: () => null }));
vi.mock('./components/StreamingExecutionBlotter', () => ({ default: () => null }));
vi.mock('./services/ConfigService', () => ({
  ConfigService: {
    getConfig: async () => ({ appName: 'OMS Admin Tool' }),
    getFeatureFlags: () => ({ quotesEnabled: false, quoteRequestsEnabled: false, streamingEnabled: true }),
  },
  DEFAULT_FEATURE_FLAGS: { quotesEnabled: false, quoteRequestsEnabled: false, streamingEnabled: true },
}));

describe('footer (SPEC-0058)', () => {
  afterEach(() => vi.restoreAllMocks());

  it('shows the current year', async () => {
    vi.spyOn(Date.prototype, 'getFullYear').mockReturnValue(2031);

    render(<App />);

    const footer = document.querySelector('.oms-footer') as HTMLElement;
    await waitFor(() => expect(footer.textContent).toBe('© 2031 Acme Capital · OMS Admin Tool'));
    expect(screen.queryByText(/2025/)).toBeNull();
  });
});
