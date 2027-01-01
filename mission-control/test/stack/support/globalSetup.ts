import { roleTokens } from '../../../src/server/oms/ClientCredentialsTokens';
import { checkStack } from './preflight';
import { loadStackConfig } from './stackConfig';

/** Runs before the first scenario; an error here ends the suite with exit code 1 (SPEC-0197 AC-3, AC-4). */
export default async function setup(): Promise<void> {
  const problems = await checkStack(loadStackConfig(), roleTokens(process.env));
  if (!problems.length) return;
  const error = new Error(['The stack is not ready, no command was sent:', ...problems.map((p) => `- ${p}`)].join('\n'));
  error.stack = ''; // where the check stands in the code helps nobody
  throw error;
}
