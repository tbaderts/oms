import { defineConfig } from 'vitest/config';

// The scenarios against the running stack, `npm run test:stack` (SPEC-0197). They have a file of
// their own because `npm test` runs every project of vitest.config.ts. One worker runs the files in
// turn without isolation, so that one Kafka reader serves them all. No retry: it would hide a fault
// between services that shows only now and then.
export default defineConfig({
  test: {
    globals: true,
    environment: 'node',
    include: ['test/stack/**/*.scenario.ts'],
    globalSetup: ['test/stack/support/globalSetup.ts'],
    isolate: false,
    fileParallelism: false,
    retry: 0,
    // Vitest's own value, test, gives kafkajs other retry times than Mission Control has (SPEC-0202).
    env: { NODE_ENV: 'production' },
    // Only a last resort: every step has its own limit and a better message (30 s on Kafka, 15 s over HTTP).
    testTimeout: 600_000,
    reporters: ['default', 'json'],
    outputFile: { json: 'test-results/stack-report.json' },
  },
});
