import { cleanup, render, screen } from '@testing-library/react';
import { RunList } from '../../src/ui/views/RunList';
import { summary } from './fixtures';

afterEach(cleanup);

describe('RunList view (SPEC-0196)', () => {
  it('shows the full number of issues, also of a run stored before the counts existed', () => {
    const createErrors = [{ clOrdId: 'r-1', status: 503, message: 'HTTP 503' }];
    render(
      <RunList
        onOpen={() => {}}
        runs={[
          { runId: 'live', readable: true, summary: summary({ runId: 'live', createErrors, issues: { createErrors: 2500, rejected: 30, incomplete: 1 } }) },
          { runId: 'old', readable: true, summary: summary({ runId: 'old', createErrors }) },
        ]}
      />,
    );
    const issues = screen.getAllByRole('row').slice(1).map((r) => r.lastElementChild!.textContent);
    expect(issues).toEqual(['2531', '1']);
  });
});
