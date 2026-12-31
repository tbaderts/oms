// The replaced names of the order version stay out of the main sources (SPEC-0190 AC-10).
// The contracts and the database columns are checked in their own modules, by schema, field and table.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { mkdirSync, mkdtempSync, readFileSync, readdirSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join, relative, sep } from 'node:path';
import { fileURLToPath } from 'node:url';

const REPO = fileURLToPath(new URL('../../../', import.meta.url));

/** Main sources, relative to the repository. A folder that is missing fails the test. */
const SOURCES = [
  'oms-contracts/src/main', 'oms-kafka-errors/src/main', 'oms-core/src/main', 'oms-core/scripts',
  'oms-streaming-service/src/main', 'oms-exchange-simulator/src/main', 'oms-price-service/src/main',
  'oms-ui/frontend/src', 'mission-control/src', 'mission-control/scripts', 'tools/api-templates',
];
const TEXT = /\.(java|avsc|ya?ml|json|properties|sql|tsx?|m?js|css|html|ps1|psm1|sh|http)$/;
const SKIPPED_DIRS = new Set(['node_modules', 'generated', 'build', 'dist']);
const TEST_FILE = /\.(test|spec)\.\w+$/;
/** Applied changelogs keep the names of their time; 039 renames the columns, so it has to name them. */
const OLD_CHANGELOG = /db\/changelog\/0([0-2]\d|3\d)-/;

/** Camel case, inside a method name (`getTxNr`) or snake case (`tx_nr`). */
const FORBIDDEN = /tx_?nr|event_?version|sequence_?number|aggregate_?(?:version|id(?![a-z]))|expected_?version|caused_?by_?version|busted_?at_?version/i;
/** The former name of an event's `command`. The bare word also means a database transaction, so only its uses as a field count. */
const TRANSACTION_FIELD = /order_events\.transaction|\{@code transaction\}|[gs]etTransaction\(/;
/** Here `eventId` only ever meant the order's version. */
const NO_EVENT_ID = /^(oms-streaming-service|mission-control)\//;
const EVENT_ID = /event_?id(?![a-z])/i;

function files(dir) {
  return readdirSync(dir, { withFileTypes: true }).flatMap((e) => {
    const p = join(dir, e.name);
    if (e.isDirectory()) return SKIPPED_DIRS.has(e.name) ? [] : files(p);
    return TEXT.test(e.name) && !TEST_FILE.test(e.name) ? [p] : [];
  });
}

function oldNames(root, sources) {
  const found = [];
  for (const file of sources.flatMap((s) => files(join(root, s)))) {
    const path = relative(root, file).split(sep).join('/');
    if (OLD_CHANGELOG.test(path)) continue;
    readFileSync(file, 'utf8').split('\n').forEach((line, i) => {
      if (FORBIDDEN.test(line) || TRANSACTION_FIELD.test(line) || (NO_EVENT_ID.test(path) && EVENT_ID.test(line))) found.push(`${path}:${i + 1}: ${line.trim()}`);
    });
  }
  return found;
}

test('no main source uses a replaced name of the order version', () => {
  assert.deepEqual(oldNames(REPO, SOURCES), []);
});

test('the check finds a planted old name', () => {
  const root = mkdtempSync(join(tmpdir(), 'version-names-'));
  const plant = (path, text) => {
    mkdirSync(dirname(join(root, path)), { recursive: true });
    writeFileSync(join(root, path), text);
  };
  try {
    const clean = 'long orderVersion = order.getVersion();\n';
    for (const [i, name] of ['getTxNr', 'tx_nr', 'eventVersion', 'sequenceNumber', 'aggregateVersion', 'aggregate_id',
      'expectedVersion', 'causedByVersion', 'busted_at_version', 'order_events.transaction', '{@code transaction}',
      'getTransaction()'].entries()) plant(`oms-core/src/main/F${i}.java`, `${clean}${name}\n`);
    plant('mission-control/src/a.ts', 'event.eventId\n');
    // allowed: the id of an event in oms-core, words that only begin alike, tests and applied changelogs
    plant('oms-core/src/main/Ok.java', `${clean}event.getEventId(); expectedOrderVersion; aggregateIdentity; // in one transaction\n`);
    plant('oms-core/src/main/resources/db/changelog/009-old.yaml', 'tx_nr\n');
    plant('mission-control/src/b.test.ts', 'eventId\n');

    const found = oldNames(root, ['oms-core/src/main', 'mission-control/src']).map((f) => f.replace(/: .*/, '')).sort();

    assert.deepEqual(found, ['mission-control/src/a.ts:1', ...Array.from({ length: 12 }, (_, i) => `oms-core/src/main/F${i}.java:2`)].sort());
  } finally {
    rmSync(root, { recursive: true });
  }
});
