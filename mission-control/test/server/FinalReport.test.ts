import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { playFixedRun } from '../support/finalReport';

describe('Final report (SPEC-0196 AC-2)', () => {
  it('equals the recorded baseline', async () => {
    // Recorded with the code before SPEC-0196. Do not record it again to make this test pass.
    const baseline = JSON.parse(readFileSync(resolve(__dirname, '../fixtures/final-report-baseline.json'), 'utf8'));
    const report = (await playFixedRun()) as { summary: { issues?: unknown } };
    delete report.summary.issues; // new with SPEC-0196
    expect(report).toEqual(baseline);
  });
});
