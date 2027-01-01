import { mergeConfig } from 'vitest/config';
import suite from '../../../vitest.stack.config';

// The suite's own configuration on a stack of fakes: no first check, no report file.
const config = mergeConfig(suite, {});
config.test = { ...config.test, include: ['test/fixtures/stack/*.scenario.ts'], globalSetup: [], reporters: ['default'], outputFile: undefined };
export default config;
