// Runs once before the browser tests: stop at once, naming the URL, if the UI is not up (AC-7).
import type { FullConfig } from '@playwright/test';
import { assertReachable } from './reachability';

export default async function globalSetup(config: FullConfig): Promise<void> {
  const baseURL = config.projects[0]?.use.baseURL;
  if (!baseURL) throw new Error('playwright.config.ts sets no baseURL');
  await assertReachable(baseURL);
}
