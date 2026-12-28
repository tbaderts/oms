import fs from 'node:fs';
import path from 'node:path';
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
  expect(within(header).getAllByRole('img').map((e) => e.getAttribute('aria-label'))).toEqual(['OMSLab logo']);
  expect(document.body.textContent).not.toMatch(/acme/i);
  const names = [...document.querySelectorAll('[aria-label], [alt], [title]')]
    .flatMap((e) => ['aria-label', 'alt', 'title'].map((a) => e.getAttribute(a) ?? ''));
  expect(names.join('|')).not.toMatch(/acme/i);
});

// SPEC-0181 AC-3: the header keeps its height, and the logo is shown whole and in its own proportions.
test('the logo fits the header', () => {
  const scss = fs.readFileSync(path.join(__dirname, 'App.scss'), 'utf8');
  const headerHeight = Number(scss.match(/\.oms-header \{[^}]*?\bheight: (\d+)px;/)?.[1]);
  expect(headerHeight).toBe(56);

  render(<App />);
  const logo = document.querySelector('.oms-header .header-logo');
  const [width, height] = ['width', 'height'].map((a) => Number(logo.getAttribute(a)));
  const [, , boxWidth, boxHeight] = logo.getAttribute('viewBox').split(' ').map(Number);
  expect(height).toBeLessThan(headerHeight);
  expect(Math.abs(width / height / (boxWidth / boxHeight) - 1)).toBeLessThan(0.01);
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
