// Browser end-to-end tests (SPEC-0110). They run on demand against a running compose stack:
//   npx playwright install chromium   (once)
//   npm run e2e                        (E2E_BASE_URL selects another host)
// They are not part of `npm test`, the spec verify command or CI.
import { defineConfig, devices } from '@playwright/test';

export const baseURL = process.env.E2E_BASE_URL ?? 'http://localhost:8080';

export default defineConfig({
  testDir: './e2e',
  testMatch: '**/*.spec.ts',
  globalSetup: './e2e/global-setup.ts',
  timeout: 90_000, // the whole test, page load included; each wait in it is 30 s
  expect: { timeout: 30_000 },
  retries: 0,
  workers: 1,
  reporter: [['list'], ['html', { open: 'never' }]],
  use: { baseURL, trace: 'retain-on-failure', screenshot: 'only-on-failure' },
  projects: [{ name: 'chromium', use: { ...devices['Desktop Chrome'] } }],
});
