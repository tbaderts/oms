// Test helper (SPEC-0097): an AuthService module whose user is already signed in, for tests that
// render <App /> and are not about sign-in. Use as
//   vi.mock('./services/AuthService', async () => (await import('./testing/signedInAuthService')).module());
// It must not import services/AuthService itself: that is the module it replaces.
//
// The tabs offered come from oms-core's entitlements, not from the token (SPEC-0130): mock
// OMSApiService.getMyEntitlements (see testing/entitlements.ts). Pass `listeners` to fire a user
// change (a renewed token) by hand, or call `renew()`.

export function module(listeners: Set<(user: unknown) => void> = new Set()) {
  const instance = {
    configure: () => {},
    ensureSignedIn: async () => ({ profile: { preferred_username: 'trader-1' } }),
    isSignedIn: () => true,
    getUserName: () => 'trader-1',
    getAccessToken: async () => 'test-token',
    signInAgain: async () => {},
    signOut: async () => {},
    /** For tests: the token is renewed, and the listeners hear of the change. */
    renew: () => {
      listeners.forEach((listener) => listener({ profile: { preferred_username: 'trader-1' } }));
    },
    onUserChanged: (listener: (user: unknown) => void) => {
      listeners.add(listener);
      return () => listeners.delete(listener);
    },
  };
  return {
    AuthService: { getInstance: () => instance },
    DEFAULT_AUTH_SETTINGS: {
      authority: 'http://localhost:8180/realms/oms', clientId: 'oms-ui', scope: 'openid profile',
    },
  };
}
