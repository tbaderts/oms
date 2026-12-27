import { RowStore } from './rowStore';

// SPEC-0057: the live blotter's rows, outside React state. Least-recently-updated eviction, a delta
// against what the grid holds, bounded however long the grid is held back, and a bulk snapshot.

type Row = { id: string; v: number };
const row = (id: string, v = 1): Row => ({ id, v });
const ids = (rows: Row[]) => rows.map(r => r.id);

describe('RowStore', () => {
  // AC-2
  it('evicts the least recently updated row', () => {
    const store = new RowStore<Row>(3);
    store.put('A', row('A'));
    store.put('B', row('B'));
    store.put('C', row('C'));
    expect(ids(store.takeDelta().add)).toEqual(['A', 'B', 'C']);

    store.put('A', row('A', 2)); // A is busy: it moves to the newest end
    store.put('D', row('D'));

    expect(ids(store.values())).toEqual(['C', 'A', 'D']);
    const delta = store.takeDelta();
    expect(delta.add).toEqual([row('D')]);
    expect(delta.update).toEqual([row('A', 2)]);
    expect(delta.remove).toEqual([row('B')]);
  });

  it('sends only the latest state of a row updated several times before a flush', () => {
    const store = new RowStore<Row>(10);
    store.put('A', row('A', 1));
    store.put('A', row('A', 2));
    store.put('A', row('A', 3));

    expect(store.takeDelta()).toEqual({ add: [row('A', 3)], update: [], remove: [] });
    expect(store.takeDelta()).toEqual({ add: [], update: [], remove: [] });
  });

  it('does not tell the grid about a row added and evicted between two flushes', () => {
    const store = new RowStore<Row>(1);
    store.put('A', row('A'));
    store.put('B', row('B'));

    expect(store.takeDelta()).toEqual({ add: [row('B')], update: [], remove: [] });
  });

  // AC-7, AC-10: held back (paused, hidden or in a background tab), the store stays bounded.
  it('stays bounded while held', () => {
    const store = new RowStore<Row>(3);
    ['A', 'B', 'C'].forEach(id => store.put(id, row(id)));
    store.takeDelta();

    for (let i = 0; i < 10_000; i++) {
      store.put(`K${i}`, row(`K${i}`, i));
    }

    expect(store.size).toBe(3);
    expect(store.pendingKeys).toBeLessThanOrEqual(6);
    const delta = store.takeDelta();
    expect(ids(delta.add)).toEqual(['K9997', 'K9998', 'K9999']);
    expect(ids(delta.remove).sort()).toEqual(['A', 'B', 'C']);
    expect(delta.update).toEqual([]);
  });

  // AC-5
  it('loads the snapshot in bulk keeping the newest', () => {
    const store = new RowStore<Row>(2);
    store.beginSnapshot();
    // The server sends the snapshot newest first.
    store.putSnapshot('S3', row('S3'));
    store.putSnapshot('S2', row('S2'));
    store.putSnapshot('S1', row('S1')); // beyond the cap: older than the rows kept
    expect(store.inSnapshot).toBe(true);
    expect(store.takeDelta()).toEqual({ add: [], update: [], remove: [] });

    store.endSnapshot();

    expect(store.inSnapshot).toBe(false);
    // Oldest first, so the newest snapshot row counts as the most recently updated.
    expect(ids(store.values())).toEqual(['S2', 'S3']);
    expect(ids(store.takeDelta().add)).toEqual(['S2', 'S3']);
    store.put('L1', row('L1'));
    expect(ids(store.values())).toEqual(['S3', 'L1']);
  });

  it('a live update of a snapshot row during the snapshot keeps the newer state', () => {
    const store = new RowStore<Row>(5);
    store.beginSnapshot();
    store.putSnapshot('S1', row('S1', 1));
    store.put('S1', row('S1', 2)); // a live event before the marker: the snapshot ends first
    expect(store.inSnapshot).toBe(false);

    expect(store.values()).toEqual([row('S1', 2)]);
  });

  it('clear removes everything the grid holds', () => {
    const store = new RowStore<Row>(5);
    store.put('A', row('A'));
    store.put('B', row('B'));
    store.takeDelta();

    store.clear();

    expect(store.size).toBe(0);
    expect(ids(store.takeDelta().remove).sort()).toEqual(['A', 'B']);
  });

  it('a lower cap evicts at once', () => {
    const store = new RowStore<Row>(5);
    ['A', 'B', 'C', 'D'].forEach(id => store.put(id, row(id)));

    store.setCap(2);

    expect(ids(store.values())).toEqual(['C', 'D']);
  });
});

// SPEC-0057 (review): a snapshot row arriving after the snapshot was shown (a slow page made
// the quiet fallback fire) is older than every row held: it may fill a free slot at the old end,
// but never evicts a newer row.
describe('RowStore late snapshot rows', () => {
  it('puts a late snapshot row at the old end and never evicts a newer one', () => {
    const store = new RowStore<Row>(3);
    store.beginSnapshot();
    store.putSnapshot('S5', row('S5'));
    store.putSnapshot('S4', row('S4'));
    store.endSnapshot();
    store.takeDelta();

    store.putOldest('S3', row('S3'));
    store.putOldest('S2', row('S2')); // full: older than all three held
    store.putOldest('S4', row('S4', 9)); // already held: the held state is newer

    expect(ids(store.values())).toEqual(['S3', 'S4', 'S5']);
    expect(store.values()[1].v).toBe(1);
    expect(store.takeDelta()).toEqual({ add: [row('S3')], update: [], remove: [] });
  });
});

// SPEC-0057 (review): when the grid refuses a transaction the store must not believe it
// holds those rows; the next delta carries them again.
describe('RowStore refused delta', () => {
  it('puts back adds, updates and removes', () => {
    const store = new RowStore<Row>(2);
    store.put('A', row('A'));
    store.put('B', row('B'));
    store.takeDelta();

    store.put('B', row('B', 2));
    store.put('C', row('C')); // evicts A
    const delta = store.takeDelta();
    expect(delta).toEqual({ add: [row('C')], update: [row('B', 2)], remove: [row('A')] });

    store.rejectLastDelta();

    expect(store.takeDelta()).toEqual(delta);
  });
});

// SPEC-0169: a row that no longer matches the server's filter is taken out by its key.
describe('RowStore remove', () => {
  it('remove takes the row out of the grid with the next delta', () => {
    const store = new RowStore<Row>(10);
    store.put('A', row('A'));
    store.put('B', row('B'));
    store.takeDelta();

    store.put('A', row('A', 2)); // changed, and gone before the grid saw the change
    store.remove('A');

    expect(store.has('A')).toBe(false);
    expect(store.size).toBe(1);
    expect(store.takeDelta()).toEqual({ add: [], update: [], remove: [row('A')] });
  });

  it('remove says nothing about a row the grid never had, or one not held', () => {
    const store = new RowStore<Row>(10);
    store.put('A', row('A'));

    store.remove('A');
    store.remove('unknown');

    expect(store.pendingKeys).toBe(0);
    expect(store.takeDelta()).toEqual({ add: [], update: [], remove: [] });
  });

  it('remove and a later put before the flush update the row in place', () => {
    const store = new RowStore<Row>(10);
    store.put('A', row('A'));
    store.takeDelta();

    store.remove('A');
    store.put('A', row('A', 3));

    expect(store.takeDelta()).toEqual({ add: [], update: [row('A', 3)], remove: [] });
  });

  it('wasEvicted tells a row that went for lack of room, until it is held again, removed or cleared', () => {
    const store = new RowStore<Row>(2);
    store.put('A', row('A'));
    store.put('B', row('B'));
    store.put('C', row('C'));
    store.put('D', row('D'));
    expect([store.wasEvicted('A'), store.wasEvicted('B'), store.wasEvicted('D'), store.wasEvicted('X')])
      .toEqual([true, true, false, false]);

    store.put('A', row('A', 2));
    store.remove('B');
    expect([store.wasEvicted('A'), store.wasEvicted('B'), store.wasEvicted('C')]).toEqual([false, false, true]);
    expect(store.forgotEvicted).toBe(false);

    store.clear();
    expect(store.wasEvicted('C')).toBe(false);
  });

  it('forgotEvicted says when too many rows were evicted to know them all', () => {
    const store = new RowStore<Row>(1, undefined, 2);
    ['A', 'B', 'C', 'D'].forEach(id => store.put(id, row(id)));
    expect(store.forgotEvicted).toBe(true);
    expect([store.wasEvicted('A'), store.wasEvicted('B'), store.wasEvicted('C')]).toEqual([false, true, true]);

    store.clear();
    expect(store.forgotEvicted).toBe(false);
  });
});

// SPEC-0173 AC-4: whichever way a row comes in, it never replaces a newer version of itself.
describe('RowStore versions', () => {
  type Versioned = { id: string; version?: number; from: string };
  const versioned = (version: number | undefined, from: string): Versioned => ({ id: 'A', version, from });
  const storeWith = (held: Versioned) => {
    const store = new RowStore<Versioned>(5, r => r.version);
    store.put('A', held);
    store.put('B', { id: 'B', version: 1, from: 'live' });
    store.takeDelta();
    return store;
  };
  const waysIn: Array<[string, (store: RowStore<Versioned>, r: Versioned) => void]> = [
    ['live', (store, r) => store.put('A', r)],
    ['snapshot', (store, r) => { store.beginSnapshot(); store.putSnapshot('A', r); store.endSnapshot(); }],
    ['late snapshot row', (store, r) => store.putOldest('A', r)],
  ];

  it.each(waysIn)('a row never goes back to an older version: %s', (from, arrives) => {
    const store = storeWith(versioned(5, 'held'));

    arrives(store, versioned(4, from));
    expect(store.takeDelta()).toEqual({ add: [], update: [], remove: [] });
    expect(store.values().map(r => r.id)).toEqual(['A', 'B']); // nor does it count as updated

    arrives(store, versioned(6, from));
    expect(store.takeDelta()).toEqual({ add: [], update: [versioned(6, from)], remove: [] });
  });

  it.each(waysIn)('a row of the same version is ignored: %s', (from, arrives) => {
    const store = storeWith(versioned(5, 'held'));
    arrives(store, versioned(5, from));
    expect(store.takeDelta()).toEqual({ add: [], update: [], remove: [] });
  });

  it.each(waysIn.slice(0, 2))('a row without a version is replaced, and replaces: %s', (from, arrives) => {
    const store = storeWith(versioned(undefined, 'held'));
    arrives(store, versioned(1, from));
    expect(store.takeDelta().update).toEqual([versioned(1, from)]);
    arrives(store, versioned(undefined, from));
    expect(store.takeDelta().update).toEqual([versioned(undefined, from)]);
  });

  it('a late snapshot row without a version replaces nothing', () => {
    const store = storeWith(versioned(5, 'held'));
    store.putOldest('A', versioned(undefined, 'late'));
    expect(store.takeDelta()).toEqual({ add: [], update: [], remove: [] });
  });

  it('a newer late snapshot row keeps its place', () => {
    const store = storeWith(versioned(5, 'held'));
    store.put('A', versioned(6, 'live')); // now the most recently updated
    store.putOldest('B', { id: 'B', version: 2, from: 'late' });
    expect(store.values().map(r => [r.id, r.version])).toEqual([['B', 2], ['A', 6]]);
  });

  it('a row read twice in one snapshot ends in its newer version, whichever came first', () => {
    for (const versions of [[4, 5], [5, 4]]) {
      const store = new RowStore<Versioned>(5, r => r.version);
      store.beginSnapshot();
      versions.forEach(version => store.putSnapshot('A', versioned(version, 'snapshot')));
      store.endSnapshot();
      expect(store.values()).toEqual([versioned(5, 'snapshot')]);
    }
  });

  it('a row that was taken out comes back with any version', () => {
    const store = storeWith(versioned(5, 'held'));
    store.remove('A');
    store.put('A', versioned(4, 'live'));
    expect(store.takeDelta().update).toEqual([versioned(4, 'live')]);
  });
});

// SPEC-0174: a new subscription for the same rows replaces them when its snapshot is in, not before.
describe('RowStore replacement', () => {
  const ids = (rows: Row[]) => rows.map(r => r.id).sort();
  const shown = () => {
    const store = new RowStore<Row>(5, r => r.v);
    store.put('A', row('A', 5));
    store.put('B', row('B', 5));
    store.takeDelta();
    return store;
  };

  it('a replacement keeps the rows until it ends', () => {
    const store = shown();
    store.beginSnapshot({ replace: true });
    store.putSnapshot('C', row('C', 1));
    store.putSnapshot('A', row('A', 4)); // what the server has now counts, whatever was shown
    expect(ids(store.values())).toEqual(['A', 'B']);
    expect(store.takeDelta()).toEqual({ add: [], update: [], remove: [] });

    store.endSnapshot();
    expect(ids(store.values())).toEqual(['A', 'C']);
    expect(store.takeDelta()).toEqual({ add: [row('C', 1)], update: [row('A', 4)], remove: [row('B', 5)] });
  });

  it('an empty replacement removes every row', () => {
    const store = shown();
    store.beginSnapshot({ replace: true });
    store.endSnapshot();
    expect(ids(store.takeDelta().remove)).toEqual(['A', 'B']);
    expect(store.size).toBe(0);
  });

  it('an abandoned replacement changes nothing', () => {
    const store = shown();
    store.beginSnapshot({ replace: true });
    store.putSnapshot('C', row('C', 1));
    store.abandonSnapshot();
    expect(store.inSnapshot).toBe(false);
    expect(ids(store.values())).toEqual(['A', 'B']);
    expect(store.takeDelta()).toEqual({ add: [], update: [], remove: [] });
    // Nor does it make the next snapshot a replacement.
    store.beginSnapshot();
    store.putSnapshot('D', row('D', 1));
    store.endSnapshot();
    expect(ids(store.values())).toEqual(['A', 'B', 'D']);
  });

  it('a replacement forgets which rows were evicted', () => {
    const store = new RowStore<Row>(1, r => r.v);
    store.put('A', row('A', 1));
    store.put('B', row('B', 1));
    expect(store.wasEvicted('A')).toBe(true);
    store.beginSnapshot({ replace: true });
    store.endSnapshot();
    expect(store.wasEvicted('A')).toBe(false);
  });
});
