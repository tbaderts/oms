import { INITIAL, toRunConfig } from '../../src/ui/views/RunLauncher';

describe('RunLauncher (SPEC-0144 AC-1, AC-2)', () => {
  it('reads targets and accounts separated by commas or lines', () => {
    const c = toRunConfig({ ...INITIAL, targets: 'http://localhost:8090, http://localhost:8095', accounts: 'A1\nA2, A3\n' });
    expect(c.targets).toEqual(['http://localhost:8090', 'http://localhost:8095']);
    expect(c.accounts).toEqual(['A1', 'A2', 'A3']);
  });

  it('sends neither when the fields are empty', () => {
    const c = toRunConfig(INITIAL);
    expect(c.targets).toBeUndefined();
    expect(c.accounts).toBeUndefined();
  });
});
