// App.tsx - Main application shell with header, tabs, and navigation
import React, { useState, useEffect, Suspense } from 'react';
import { ConfigService, FeatureFlags, DEFAULT_FEATURE_FLAGS } from './services/ConfigService';
import { AuthService, DEFAULT_AUTH_SETTINGS } from './services/AuthService';
import OrderBlotter from './components/OrderBlotter';
import ExecutionBlotter from './components/ExecutionBlotter';
import StreamingOrderBlotter from './components/StreamingOrderBlotter';
import StreamingExecutionBlotter from './components/StreamingExecutionBlotter';
import OrderEntry from './components/OrderEntry';
import OutboxView from './components/OutboxView';
import DeadLetterView from './components/DeadLetterView';
import AcmeLogo from './components/AcmeLogo';
import Icon from './components/icons/Icon';
import './App.scss';

// SPEC-0057: the load harness, loaded only when the URL asks for it (?loadHarness), so normal
// users download none of it.
const LoadHarness = React.lazy(() => import('./loadHarness/LoadHarness'));

type TabType = 'orders' | 'executions' | 'orderEntry' | 'outbox' | 'deadLetters' | 'quotes' | 'quoteRequests';
type DataMode = 'rest' | 'streaming';

const OmsApp: React.FC = () => {
  const [appName, setAppName] = useState('OMS Admin Tool');
  const [activeTab, setActiveTab] = useState<TabType>('orders');
  const [userName, setUserName] = useState<string | null>(() => AuthService.getInstance().getUserName());
  const [dataMode, setDataMode] = useState<DataMode>('streaming'); // Default to streaming mode
  const [featureFlags, setFeatureFlags] = useState<FeatureFlags>(DEFAULT_FEATURE_FLAGS);

  useEffect(() => {
    // Load configuration
    ConfigService.getConfig().then(config => {
      setAppName(config.appName);
      setFeatureFlags(ConfigService.getFeatureFlags());
    });

    // The signed-in user's name, kept current across token renewals (SPEC-0097)
    const authService = AuthService.getInstance();
    return authService.onUserChanged(() => setUserName(authService.getUserName()));
  }, []);

  // The blotter views, one per data mode and tab. A view is mounted the first time it is shown and
  // then kept mounted while hidden (SPEC-0056): a live blotter keeps its subscription and rows, so a
  // tab or mode switch never re-downloads the snapshot, and a REST blotter keeps its page.
  const effectiveMode: DataMode = featureFlags.streamingEnabled && dataMode === 'streaming' ? 'streaming' : 'rest';
  const activeView = `${effectiveMode}:${activeTab}`;
  const [visitedViews, setVisitedViews] = useState<string[]>([]);
  useEffect(() => {
    setVisitedViews(views => (views.includes(activeView) ? views : [...views, activeView]));
  }, [activeView]);

  // Each blotter is told whether its view is shown: a hidden one keeps its subscription or page,
  // but does not save state or auto-refresh, and re-reads the shared state when shown again.
  const BLOTTER_VIEWS: Record<string, (active: boolean) => React.ReactNode> = {
    'streaming:orders': active => <StreamingOrderBlotter active={active} />,
    'streaming:executions': active => <StreamingExecutionBlotter active={active} />,
    'rest:orders': active => <OrderBlotter active={active} />,
    'rest:executions': active => <ExecutionBlotter active={active} />,
  };
  const mountedViews = visitedViews.includes(activeView) ? visitedViews : [...visitedViews, activeView];

  // Order entry (SPEC-0072) does not depend on the data mode; once opened it stays mounted, so a
  // half-filled ticket survives a look at the blotters.
  const [orderEntryOpened, setOrderEntryOpened] = useState(false);
  useEffect(() => {
    if (activeTab === 'orderEntry') setOrderEntryOpened(true);
  }, [activeTab]);

  // The operator views (SPEC-0075): each loads when its tab is first opened and then stays mounted,
  // so switching tabs keeps its filter, page and open detail.
  const [operationsOpened, setOperationsOpened] = useState<{ outbox: boolean; deadLetters: boolean }>({
    outbox: false,
    deadLetters: false,
  });
  useEffect(() => {
    if (activeTab === 'outbox' || activeTab === 'deadLetters') {
      setOperationsOpened((opened) => (opened[activeTab] ? opened : { ...opened, [activeTab]: true }));
    }
  }, [activeTab]);

  return (
    <div className="oms-app">
      {/* Header */}
      <header className="oms-header">
        <div className="header-left">
          <AcmeLogo width={168} height={42} color="currentColor" className="header-logo" />
          <span className="header-divider" aria-hidden="true" />
          <h1>{appName}</h1>
        </div>
        <div className="header-right">
          {featureFlags.streamingEnabled && (
            <div className="mode-toggle" role="group" aria-label="Data mode">
              {/* Named for what the trader sees (SPEC-0059); the internal modes stay 'streaming' and 'rest'. */}
              <button
                className={`mode-button ${dataMode === 'streaming' ? 'active' : ''}`}
                aria-pressed={dataMode === 'streaming'}
                onClick={() => setDataMode('streaming')}
                title="Live: orders and executions as they happen"
              >
                Live
              </button>
              <button
                className={`mode-button ${dataMode === 'rest' ? 'active' : ''}`}
                aria-pressed={dataMode === 'rest'}
                onClick={() => setDataMode('rest')}
                title="History: search and page through stored orders and executions"
              >
                History
              </button>
            </div>
          )}
          {/* Signed in through the identity provider (SPEC-0097); oms-core records this name as the principal. */}
          <span className="signed-in-user" title="Signed in as">
            <Icon name="key" />
            {userName ?? 'Signed in'}
          </span>
          <button className="authorize-button" onClick={() => void AuthService.getInstance().signOut()}>
            Sign out
          </button>
        </div>
      </header>

      {/* Navigation Tabs */}
      <nav className="oms-tabs">
        <button
          className={`tab ${activeTab === 'orders' ? 'active' : ''}`}
          onClick={() => setActiveTab('orders')}
        >
          Orders
        </button>
        <button
          className={`tab ${activeTab === 'executions' ? 'active' : ''}`}
          onClick={() => setActiveTab('executions')}
        >
          Executions
        </button>
        <button
          className={`tab ${activeTab === 'orderEntry' ? 'active' : ''}`}
          onClick={() => setActiveTab('orderEntry')}
        >
          Order Entry
        </button>
        <button
          className={`tab ${activeTab === 'outbox' ? 'active' : ''}`}
          onClick={() => setActiveTab('outbox')}
        >
          Outbox
        </button>
        <button
          className={`tab ${activeTab === 'deadLetters' ? 'active' : ''}`}
          onClick={() => setActiveTab('deadLetters')}
        >
          Dead letters
        </button>
        {featureFlags.quotesEnabled && (
          <button
            className={`tab ${activeTab === 'quotes' ? 'active' : ''}`}
            onClick={() => setActiveTab('quotes')}
          >
            Quotes
          </button>
        )}
        {featureFlags.quoteRequestsEnabled && (
          <button
            className={`tab ${activeTab === 'quoteRequests' ? 'active' : ''}`}
            onClick={() => setActiveTab('quoteRequests')}
          >
            Quote Requests
          </button>
        )}
      </nav>

      {/* Content Area */}
      <main className="oms-content">
        {mountedViews
          .filter(view => view in BLOTTER_VIEWS)
          .map(view => (
            <div
              key={view}
              data-view={view}
              className="blotter-view"
              hidden={view !== activeView}
              style={view !== activeView ? { display: 'none' } : undefined}
            >
              {BLOTTER_VIEWS[view](view === activeView)}
            </div>
          ))}
        {(orderEntryOpened || activeTab === 'orderEntry') && (
          <div
            className="blotter-view"
            hidden={activeTab !== 'orderEntry'}
            style={activeTab !== 'orderEntry' ? { display: 'none' } : undefined}
          >
            <OrderEntry onShowOrders={() => setActiveTab('orders')} />
          </div>
        )}
        {(operationsOpened.outbox || activeTab === 'outbox') && (
          <div
            className="blotter-view"
            hidden={activeTab !== 'outbox'}
            style={activeTab !== 'outbox' ? { display: 'none' } : undefined}
          >
            <OutboxView />
          </div>
        )}
        {(operationsOpened.deadLetters || activeTab === 'deadLetters') && (
          <div
            className="blotter-view"
            hidden={activeTab !== 'deadLetters'}
            style={activeTab !== 'deadLetters' ? { display: 'none' } : undefined}
          >
            <DeadLetterView />
          </div>
        )}
        {activeTab === 'quotes' && <div>Quotes blotter (coming soon)</div>}
        {activeTab === 'quoteRequests' && <div>Quote Requests blotter (coming soon)</div>}
      </main>

      {/* Footer */}
      <footer className="oms-footer">
        <span className="footer-text">© {new Date().getFullYear()} Acme Capital · {appName}</span>
      </footer>
    </div>
  );
};

/**
 * Nothing is shown until the user is signed in (SPEC-0097): the sign-in settings come from
 * /api/config, then the browser goes to the identity provider unless a valid session exists.
 */
const AuthGate: React.FC<{ children: () => React.ReactNode }> = ({ children }) => {
  const [signedIn, setSignedIn] = useState(() => AuthService.getInstance().isSignedIn());
  const [failure, setFailure] = useState<string | null>(null);

  useEffect(() => {
    if (signedIn) return undefined;
    let cancelled = false;
    ConfigService.getConfig()
      .then(config => {
        const auth = AuthService.getInstance();
        auth.configure(config.auth ?? DEFAULT_AUTH_SETTINGS);
        return auth.ensureSignedIn();
      })
      .then(user => {
        if (!cancelled && user) setSignedIn(true);
      })
      .catch(error => {
        if (!cancelled) setFailure(error instanceof Error ? error.message : String(error));
      });
    return () => {
      cancelled = true;
    };
    // Runs once: a sign-in either completes here or leaves the page.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  if (!signedIn) {
    return (
      <div className="loading-overlay" role="status">
        {failure ? `Sign-in failed: ${failure}` : 'Signing in…'}
      </div>
    );
  }
  return <>{children()}</>;
};

const App: React.FC = () => (
  <AuthGate>
    {/* Decided after sign-in: the sign-in callback URL has no query; the gate restores the original
        one (e.g. ?loadHarness) before it renders this. */}
    {() =>
      new URLSearchParams(window.location.search).has('loadHarness') ? (
        <Suspense fallback={<div className="loading-overlay">Loading load harness...</div>}>
          <LoadHarness />
        </Suspense>
      ) : (
        <OmsApp />
      )
    }
  </AuthGate>
);

export default App;
