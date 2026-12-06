// SPEC-0097 AC-7: the UI signs in through the identity provider (authorization code with PKCE).
import type { User, UserManager, UserManagerSettings } from 'oidc-client-ts';
import { AuthService } from './AuthService';

function fakeUser(overrides: Partial<User> = {}): User {
  return {
    access_token: 'access-1',
    expired: false,
    state: undefined,
    profile: { sub: 'f3a1', preferred_username: 'trader-1' },
    ...overrides,
  } as unknown as User;
}

function fakeManager(stored: User | null = null) {
  const manager = {
    settings: undefined as UserManagerSettings | undefined,
    getUser: vi.fn(async () => stored),
    signinRedirect: vi.fn(async () => undefined),
    signinRedirectCallback: vi.fn(async () => fakeUser({ state: '/orders?tab=1' } as Partial<User>)),
    removeUser: vi.fn(async () => undefined),
    signoutRedirect: vi.fn(async () => undefined),
    events: { addUserLoaded: vi.fn(), addUserUnloaded: vi.fn(), addSilentRenewError: vi.fn() },
  };
  return manager;
}

function serviceOver(manager: ReturnType<typeof fakeManager>): AuthService {
  const service = AuthService.createForTests(settings => {
    manager.settings = settings;
    return manager as unknown as UserManager;
  });
  service.configure({ authority: 'http://idp/realms/oms', clientId: 'oms-ui' });
  return service;
}

describe('AuthService (SPEC-0097)', () => {
  afterEach(() => window.history.replaceState({}, '', '/'));

  it('redirectsToSignInWithoutAUser', async () => {
    window.history.replaceState({}, '', '/blotter?x=1');
    const manager = fakeManager(null);
    const service = serviceOver(manager);

    expect(await service.ensureSignedIn()).toBeNull();

    expect(manager.signinRedirect).toHaveBeenCalledWith({ state: '/blotter?x=1' });
    expect(manager.settings).toMatchObject({
      authority: 'http://idp/realms/oms',
      client_id: 'oms-ui',
      response_type: 'code',
      redirect_uri: `${window.location.origin}/`,
      automaticSilentRenew: true,
    });
  });

  it('redirectsToSignInWhenTheStoredUserExpired', async () => {
    const manager = fakeManager(fakeUser({ expired: true } as Partial<User>));
    const service = serviceOver(manager);

    expect(await service.ensureSignedIn()).toBeNull();
    expect(manager.signinRedirect).toHaveBeenCalledTimes(1);
  });

  it('completesTheCallbackAndRestoresThePath', async () => {
    window.history.replaceState({}, '', '/?code=abc&state=xyz');
    const manager = fakeManager(null);
    const service = serviceOver(manager);

    const user = await service.ensureSignedIn();

    expect(user?.access_token).toBe('access-1');
    expect(manager.signinRedirectCallback).toHaveBeenCalled();
    expect(manager.signinRedirect).not.toHaveBeenCalled();
    expect(window.location.pathname + window.location.search).toBe('/orders?tab=1');
    expect(service.getUserName()).toBe('trader-1');
    expect(service.isSignedIn()).toBe(true);
  });

  it('returnsTheStoredTokenWhileValid', async () => {
    const manager = fakeManager(fakeUser());
    const service = serviceOver(manager);

    await service.ensureSignedIn();

    expect(manager.signinRedirect).not.toHaveBeenCalled();
    expect(await service.getAccessToken()).toBe('access-1');
    expect(service.getUserName()).toBe('trader-1');
  });

  it('signsInAgainOnlyOnceForABurst', async () => {
    const manager = fakeManager(fakeUser());
    const service = serviceOver(manager);

    await Promise.all([service.signInAgain(), service.signInAgain(), service.signInAgain()]);

    expect(manager.removeUser).toHaveBeenCalledTimes(1);
    expect(manager.signinRedirect).toHaveBeenCalledTimes(1);
  });
});
