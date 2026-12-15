import React from 'react';
import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import App from './App';
import { AuthService } from './services/AuthService';

// SPEC-0130 (after SPEC-0129): oms-ui offers only the features oms-core says the signed-in user is
// entitled to (GET /api/query/me), whatever roles the token carries. The blotters and order entry are
// stubbed; the Outbox and Dead letters views are real over a mocked API, so a hidden view provably
// sends no Admin request.

vi.mock('./services/AuthService', async () => (await import('./testing/signedInAuthService')).module());
vi.mock('./components/OrderBlotter', () => ({ default: () => <div>REST orders</div> }));
vi.mock('./components/ExecutionBlotter', () => ({ default: () => <div>REST executions</div> }));
vi.mock('./components/StreamingOrderBlotter', () => ({ default: () => <div>Live orders</div> }));
vi.mock('./components/StreamingExecutionBlotter', () => ({ default: () => <div>Live executions</div> }));
vi.mock('./components/OrderEntry', () => ({ default: () => <div>Order entry</div> }));
vi.mock('./services/ConfigService', () => ({
  ConfigService: {
    getConfig: async () => ({ appName: 'OMS' }),
    getFeatureFlags: () => ({ quotesEnabled: false, quoteRequestsEnabled: false, streamingEnabled: true }),
  },
  DEFAULT_FEATURE_FLAGS: { quotesEnabled: false, quoteRequestsEnabled: false, streamingEnabled: true },
}));

const mockSummary = vi.fn();
const mockMessages = vi.fn();
const mockTopics = vi.fn();
const mockEntitlements = vi.fn();
vi.mock('./services/OMSApiService', () => ({
  OMSApiService: {
    getInstance: async () => ({
      getMyEntitlements: (...args: any[]) => mockEntitlements(...args),
      getOutboxSummary: (...args: any[]) => mockSummary(...args),
      getOutboxMessages: (...args: any[]) => mockMessages(...args),
      getOutboxMessage: vi.fn(),
      getDeadLetterTopics: (...args: any[]) => mockTopics(...args),
      getDeadLetterRecords: vi.fn(),
    }),
  },
}));

const TABS = ['Orders', 'Executions', 'Order Entry', 'Outbox', 'Dead letters'];

const answer = (commandTypes: string[], admin: boolean) => ({ user: 'trader-1', commandTypes, admin });
// As oms-core serves them (UserQueryControllerWebMvcTest): trader-1 holds oms-client and oms-trader, ops-1 oms-ops.
const TRADER = answer(['OrderCancelRequestCmd', 'OrderCreateCmd', 'OrderPlaceCmd', 'OrderReplaceRequestCmd'], false);
const OPS = answer(['ExecutionBustCmd', 'ExecutionCorrectCmd', 'ExecutionWhackCmd', 'OrderCloseCmd', 'OrderExpireCmd'], true);

/** The test helper's AuthService: fires a user change (a sign-in or a renewed token). */
const auth = () => AuthService.getInstance() as unknown as { renew: () => void; getRoles?: unknown };

/** The top-level tabs shown, in order. */
const shownTabs = () => {
  const nav = document.querySelector('nav.oms-tabs') as HTMLElement;
  return Array.from(nav.querySelectorAll('button')).map((b) => b.textContent);
};

const settle = async () => {
  await act(async () => undefined);
  await act(async () => undefined);
};

const renderWith = async (entitlements: unknown) => {
  mockEntitlements.mockResolvedValue(entitlements);
  render(<App />);
  await settle();
};

beforeEach(() => {
  mockEntitlements.mockReset();
  mockSummary.mockReset().mockResolvedValue({ pending: 0, stuck: 0, held: 0, maxAttempts: 10 });
  mockMessages.mockReset().mockResolvedValue({ content: [], page: { size: 50, totalElements: 0, totalPages: 0, number: 0 } });
  mockTopics.mockReset().mockResolvedValue([]);
});

describe('App tabs by entitlement (SPEC-0130)', () => {
  // AC-6
  it.each([
    ['client and trader', TRADER, ['Orders', 'Executions', 'Order Entry']],
    ['a user without OrderCreateCmd', answer(['OrderCancelRequestCmd', 'OrderPlaceCmd', 'OrderReplaceRequestCmd'], false), ['Orders', 'Executions']],
    ['ops', OPS, ['Orders', 'Executions', 'Outbox', 'Dead letters']],
    ['client and ops', answer(['ExecutionBustCmd', 'OrderCancelRequestCmd', 'OrderCreateCmd', 'OrderReplaceRequestCmd'], true), TABS],
    ['no OMS role', answer([], false), ['Orders', 'Executions']],
  ])('tabs follow the entitlements oms-core serves: %s', async (_name, entitlements, tabs) => {
    await renderWith(entitlements);

    expect(shownTabs()).toEqual(tabs);
    expect(mockEntitlements).toHaveBeenCalledTimes(1);
    if (!(entitlements as { admin: boolean }).admin) {
      expect(mockSummary).not.toHaveBeenCalled();
      expect(mockMessages).not.toHaveBeenCalled();
      expect(mockTopics).not.toHaveBeenCalled();
    }
  });

  // AC-6: the token carries no roles; the tabs come from the answer alone
  it('a token without any roles claim still gets the tabs it is entitled to', async () => {
    expect(auth().getRoles).toBeUndefined();

    await renderWith(answer(['OrderCreateCmd'], true));

    expect(shownTabs()).toEqual(TABS);
  });

  // AC-7
  it("when the entitlements can't be fetched only Orders and Executions show", async () => {
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {});
    mockEntitlements.mockRejectedValue(new Error('Request failed with status code 503'));
    render(<App />);
    await settle();

    expect(shownTabs()).toEqual(['Orders', 'Executions']);
    expect(screen.queryByRole('alert')).toBeNull();
    expect(screen.getByText('Live orders')).toBeVisible();
    expect(warn).toHaveBeenCalled();
    warn.mockRestore();
  });

  // AC-7
  it('a user change fetches the entitlements again', async () => {
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {});
    mockEntitlements.mockRejectedValueOnce(new Error('Network Error'));
    render(<App />);
    await settle();
    expect(shownTabs()).toEqual(['Orders', 'Executions']);

    mockEntitlements.mockResolvedValueOnce(TRADER);
    act(() => auth().renew());
    await settle();

    expect(mockEntitlements).toHaveBeenCalledTimes(2);
    expect(shownTabs()).toEqual(['Orders', 'Executions', 'Order Entry']);
    warn.mockRestore();
  });

  // AC-8
  it("a withdrawn feature's open tab falls back to Orders", async () => {
    await renderWith(answer(['OrderCreateCmd'], true));
    fireEvent.click(screen.getByRole('button', { name: 'Outbox' }));
    await waitFor(() => expect(mockSummary).toHaveBeenCalled());
    expect(document.querySelector('.outbox-view')).not.toBeNull();

    mockEntitlements.mockResolvedValueOnce(TRADER);
    act(() => auth().renew());
    await settle();

    expect(shownTabs()).toEqual(['Orders', 'Executions', 'Order Entry']);
    expect(screen.getByText('Live orders')).toBeVisible();
    expect(document.querySelector('.outbox-view')).toBeNull();

    // and back: the tab is offered again
    mockEntitlements.mockResolvedValueOnce(OPS);
    act(() => auth().renew());
    await settle();
    expect(shownTabs()).toEqual(['Orders', 'Executions', 'Outbox', 'Dead letters']);
  });
});
