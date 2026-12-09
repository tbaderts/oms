import { defineConfig } from 'vitest/config';
import react from '@vitejs/plugin-react';

// Two projects (SPEC-0115): the React component tests under test/ui run in jsdom, the server and
// repository tests in node. Each project inherits the root plugins, globals, setup file and timeout
// (extends: true). The node project lists its folders instead of excluding test/ui: a project's own
// `exclude` replaces the CLI `--exclude` that `npm test` uses to run LoadGenerator separately.
// A new test folder must be added to one of the two includes.
export default defineConfig({
  plugins: [react()],
  test: {
    globals: true,
    setupFiles: ['test/setup.ts'],
    testTimeout: 20_000,
    projects: [
      {
        extends: true,
        test: { name: 'ui', environment: 'jsdom', include: ['test/ui/**/*.test.{ts,tsx}'] },
      },
      {
        extends: true,
        test: {
          name: 'node',
          environment: 'node',
          include: ['test/server/**/*.test.{ts,tsx}', 'test/repo/**/*.test.{ts,tsx}'],
        },
      },
    ],
  },
});
