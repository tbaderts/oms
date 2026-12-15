// gridOptions.test.ts - The blotters' default column definitions enable no column filter (SPEC-0132):
// AG Grid Community filters only the rows a grid holds, and the blotters filter on the server. The
// order detail Fills grid holds every fill of its order, so it keeps its client-side filters.
import { FILLS_DEFAULT_COL_DEF, HISTORY_DEFAULT_COL_DEF, LIVE_DEFAULT_COL_DEF } from './gridOptions';

describe('default column definitions (SPEC-0132 AC-1)', () => {
  it('blotter defaults enable no filter', () => {
    expect(HISTORY_DEFAULT_COL_DEF.filter).toBe(false);
    expect(LIVE_DEFAULT_COL_DEF.filter).toBe(false);
    expect(HISTORY_DEFAULT_COL_DEF.sortable).toBe(true);
    expect(LIVE_DEFAULT_COL_DEF.enableCellChangeFlash).toBe(true);
  });

  it('the Fills grid keeps its column filters', () => {
    expect(FILLS_DEFAULT_COL_DEF).toEqual({ sortable: true, filter: true, resizable: true });
  });
});
