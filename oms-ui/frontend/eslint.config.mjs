// ESLint flat config (SPEC-0110): replaces CRA's `eslintConfig: react-app`. The hook rules are the
// part that catches real bugs. Lint (`npm run lint`) runs in CI on every push (SPEC-0187) and as one of
// oms-ui's spec verify commands (SPEC-0126), where an error fails the run; warnings do not. It is not
// part of the gradle build or the tests.
import tseslint from 'typescript-eslint';
import reactHooks from 'eslint-plugin-react-hooks';

export default tseslint.config(
  { ignores: ['build/**', 'node_modules/**', 'test-results/**', 'playwright-report/**'] },
  {
    files: ['src/**/*.{ts,tsx,js,jsx}'],
    languageOptions: {
      parser: tseslint.parser,
      parserOptions: { ecmaFeatures: { jsx: true } },
    },
    plugins: { 'react-hooks': reactHooks },
    linterOptions: { reportUnusedDisableDirectives: 'off' },
    rules: {
      'react-hooks/rules-of-hooks': 'error',
      'react-hooks/exhaustive-deps': 'warn',
    },
  },
);
