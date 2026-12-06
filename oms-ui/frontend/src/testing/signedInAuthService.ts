// Test helper (SPEC-0097): an AuthService module whose user is already signed in, for tests that
// render <App /> and are not about sign-in. Use as
//   vi.mock('./services/AuthService', async () => (await import('./testing/signedInAuthService')).module());
// It must not import services/AuthService itself: that is the module it replaces.
export function module() {
  const instance = {
    configure: () => {},
    ensureSignedIn: async () => ({ profile: { preferred_username: 'trader-1' } }),
    isSignedIn: () => true,
    getUserName: () => 'trader-1',
    getAccessToken: async () => 'test-token',
    signInAgain: async () => {},
    signOut: async () => {},
    onUserChanged: () => () => {},
  };
  return {
    AuthService: { getInstance: () => instance },
    DEFAULT_AUTH_SETTINGS: { authority: 'http://localhost:8180/realms/oms', clientId: 'oms-ui', scope: 'openid profile' },
  };
}
