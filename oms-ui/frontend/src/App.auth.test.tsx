import React from 'react';
import { render, screen, waitFor } from '@testing-library/react';
import App from './App';

// SPEC-0097 AC-7: nothing is shown until the user is signed in; then the header names the user and
// offers "Sign out" instead of the old paste-a-token "Authorize" button.
const auth = vi.hoisted(() => {
  let resolveSignIn: (user: unknown) => void = () => {};
  return {
    configure: vi.fn(),
    ensureSignedIn: vi.fn(() => new Promise(resolve => { resolveSignIn = resolve; })),
    signIn: (user: unknown) => resolveSignIn(user),
    getUserName: vi.fn(() => 'trader-1'),
    isSignedIn: vi.fn(() => false),
    signOut: vi.fn(async () => {}),
    onUserChanged: vi.fn(() => () => {}),
  };
});

vi.mock('./services/AuthService', () => ({
  AuthService: { getInstance: () => auth },
  DEFAULT_AUTH_SETTINGS: { authority: 'http://default', clientId: 'oms-ui' },
}));
vi.mock('./loadHarness/LoadHarness', () => ({ default: () => <div>Load harness</div> }));
vi.mock('./services/OMSApiService', async () => (await import('./testing/entitlements')).omsApiServiceModule());
vi.mock('./components/OrderBlotter', () => ({ default: () => null }));
vi.mock('./components/ExecutionBlotter', () => ({ default: () => null }));
vi.mock('./components/StreamingOrderBlotter', () => ({ default: () => <div>Live orders</div> }));
vi.mock('./components/StreamingExecutionBlotter', () => ({ default: () => null }));
vi.mock('./services/ConfigService', () => ({
  ConfigService: {
    getConfig: async () => ({ appName: 'OMS Admin Tool', auth: { authority: 'http://idp/realms/oms', clientId: 'oms-ui' } }),
    getFeatureFlags: () => ({ quotesEnabled: false, quoteRequestsEnabled: false, streamingEnabled: true }),
  },
  DEFAULT_FEATURE_FLAGS: { quotesEnabled: false, quoteRequestsEnabled: false, streamingEnabled: true },
}));

describe('sign-in gate (SPEC-0097)', () => {
  it('showsSigningInUntilAuthenticated', async () => {
    render(<App />);

    expect(screen.getByRole('status')).toHaveTextContent('Signing in');
    await waitFor(() => expect(auth.ensureSignedIn).toHaveBeenCalled());
    expect(auth.configure).toHaveBeenCalledWith({ authority: 'http://idp/realms/oms', clientId: 'oms-ui' });
    expect(screen.queryByText('Live orders')).toBeNull();
  });

  it('showsUserNameAndNoAuthorizeButton', async () => {
    render(<App />);
    await waitFor(() => expect(auth.ensureSignedIn).toHaveBeenCalled());
    auth.signIn({ profile: { preferred_username: 'trader-1' } });

    expect(await screen.findByText('Live orders')).toBeInTheDocument();
    expect(screen.getByTitle('Signed in as')).toHaveTextContent('trader-1');
    expect(screen.getByRole('button', { name: 'Sign out' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Authoriz/ })).toBeNull();
  });

  it('opensTheLoadHarnessWhenSignInRestoresItsUrl', async () => {
    // The sign-in callback URL has no query; ensureSignedIn restores the original one (?loadHarness).
    window.history.replaceState(null, '', '/?code=c&state=s');
    try {
      render(<App />);
      await waitFor(() => expect(auth.ensureSignedIn).toHaveBeenCalled());
      window.history.replaceState(null, '', '/?loadHarness');
      auth.signIn({ profile: { preferred_username: 'trader-1' } });

      expect(await screen.findByText('Load harness')).toBeInTheDocument();
      expect(screen.queryByText('Live orders')).toBeNull();
    } finally {
      window.history.replaceState(null, '', '/');
    }
  });
});
