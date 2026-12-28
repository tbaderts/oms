import { render, screen, within } from '@testing-library/react';
import App from './App';

// The shell renders the real blotters. Their start-up reads the config and the metamodel; served by
// mocks, it settles while the test runs. Over HTTP it settled after jsdom was torn down, which Jest
// ignored and Vitest reports as an unhandled rejection that fails the run (SPEC-0110).
// Signed in already (SPEC-0097): these tests are not about sign-in.
vi.mock('./services/AuthService', async () => (await import('./testing/signedInAuthService')).module());
vi.mock('./services/OMSApiService', async () => (await import('./testing/entitlements')).omsApiServiceModule());
vi.mock('./services/ConfigService', async (importOriginal) => {
  const actual = await importOriginal();
  return {
    ...actual,
    ConfigService: {
      getConfig: async () => ({ appName: 'OMS Admin Tool', apiBaseUrl: '', streamingUrl: 'ws://test' }),
      getFeatureFlags: () => actual.DEFAULT_FEATURE_FLAGS,
    },
  };
});
vi.mock('./services/MetamodelService', () => ({
  MetamodelService: {
    getInstance: () => ({
      getMetamodelAsync: async () => undefined,
      getMetamodel: () => ({ displayName: 'Blotter', defaultColumns: ['orderId'], fields: [], primaryKey: 'orderId' }),
      getFilterableFields: () => [],
    }),
  },
}));

// SPEC-0179 AC-1: the header carries the project's own brand, and nothing is left of the old one.
test('the header shows the OMSLab logo and no other brand', () => {
  render(<App />);
  const header = document.querySelector('.oms-header');
  expect(within(header).getByRole('img', { name: 'OMSLab logo' })).toBeInTheDocument();
  expect(document.body.textContent).not.toMatch(/acme/i);
  const names = [...document.querySelectorAll('[aria-label], [alt], [title]')]
    .flatMap((e) => ['aria-label', 'alt', 'title'].map((a) => e.getAttribute(a) ?? ''));
  expect(names.join('|')).not.toMatch(/acme/i);
});

// AC-6 (SPEC-0054): the app shell is the public face — no emoji glyphs in the chrome.
test('noEmojiInControls: header, tabs and footer contain no emoji glyphs', () => {
  render(<App />);

  const shell = document.querySelector('.oms-app');
  expect(shell).not.toBeNull();
  expect(shell.textContent).not.toMatch(
    /[\u{1F300}-\u{1FAFF}\u{2600}-\u{27BF}\u{2B00}-\u{2BFF}\u{FE0F}\u{25FB}-\u{25FE}]/u
  );
});

// SPEC-0059 AC-8: the data modes are named for what the trader sees, Live first and selected.
test('mode toggle reads Live and History', () => {
  render(<App />);
  const live = screen.getByRole('button', { name: 'Live' });
  const history = screen.getByRole('button', { name: 'History' });
  expect(live.getAttribute('aria-pressed')).toBe('true');
  expect(history.getAttribute('aria-pressed')).toBe('false');
  expect(live.compareDocumentPosition(history) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
  expect(screen.queryByRole('button', { name: 'REST' })).toBeNull();
  expect(screen.queryByRole('button', { name: 'Streaming' })).toBeNull();
});
