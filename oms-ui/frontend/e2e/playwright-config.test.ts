// @vitest-environment node
// SPEC-0110 AC-6, AC-7: a failing e2e run keeps its evidence, fails inside 60 s, and checks the
// base URL first.
import config, { baseURL } from '../playwright.config';

describe('playwright.config.ts', () => {
  it('keeps trace and screenshot on failure, 30 s waits, no retries', () => {
    expect(config.use?.trace).toBe('retain-on-failure');
    expect(config.use?.screenshot).toBe('only-on-failure');
    expect(config.expect?.timeout).toBeLessThanOrEqual(30_000);
    expect(config.retries).toBe(0);
    expect(config.workers).toBe(1);
  });

  it('checks the base URL in global setup, defaulting to the compose oms-ui on 8080', () => {
    expect(config.globalSetup).toMatch(/global-setup/);
    expect(config.use?.baseURL).toBe(baseURL);
    if (!process.env.E2E_BASE_URL) expect(baseURL).toBe('http://localhost:8080');
  });

  it('runs only the browser specs, in Chromium', () => {
    expect(config.testDir).toMatch(/e2e$/);
    expect(config.testMatch).toBe('**/*.spec.ts');
    expect(config.projects?.map((p) => p.name)).toEqual(['chromium']);
  });
});
