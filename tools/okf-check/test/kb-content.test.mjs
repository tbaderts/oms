// What the knowledge base says, checked against the code and against its own promises (SPEC-0184).
// okf-check validates structure; these tests catch pages that describe things which do not exist.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync, readdirSync } from 'node:fs';
import { basename, join, relative, sep } from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
import { RELATED_TYPES, RELATIONS, SKIP_ROOT_DIRS, checkBundle, parseFrontMatter } from '../okf-check.mjs';

const REPO = fileURLToPath(new URL('../../../', import.meta.url));
const KB = join(REPO, 'oms-knowledge-base');

function walk(dir) {
  return readdirSync(dir, { withFileTypes: true }).flatMap((e) => {
    const p = join(dir, e.name);
    if (e.isDirectory()) return dir === KB && SKIP_ROOT_DIRS.has(e.name) ? [] : walk(p);
    return [p];
  });
}
/** Every file of the bundle: { path (bundle-relative), fm, body }; fm and body only for markdown. */
const FILES = walk(KB).map((p) => {
  const path = relative(KB, p).split(sep).join('/');
  return path.endsWith('.md') ? { path, ...parseFrontMatter(readFileSync(p, 'utf8')) } : { path };
});
const page = (path) => FILES.find((f) => f.path === path);

// ----- AC-1: no reviews -----

/** Evaluations of a live tool, not reviews of the system or of the knowledge base. */
const NOT_A_REVIEW = /^delivery\/reviewer-eval/;

export function reviewDocuments(files) {
  return files.filter(({ path, fm }) => !NOT_A_REVIEW.test(path)
    && (fm?.type === 'Assessment' || /(^|[/_-])(review|assessment)s?([/_.-]|$)/i.test(path)))
    .map((f) => f.path);
}

test('no review or assessment documents', () => {
  assert.deepEqual(reviewDocuments(FILES), []);
  assert.ok(!page('okf-conventions.md').fm.type_vocabulary.includes('Assessment'), 'Assessment is still in the type vocabulary');
});

test('a review document is found by type, folder or name', () => {
  const files = [
    { path: 'a/x.md', fm: { type: 'Assessment' } }, { path: 'architecture/assessments/run.json' },
    { path: 'semantic-layer/kb-review-2027-01.md' }, { path: 'a/architecture-review.md' },
    { path: 'reviews/2027-01.md' }, { path: 'architecture-reviews.md' }, { path: 'kb_review.md' }, { path: 'KB-REVIEW-REPORT.md' },
    { path: 'delivery/reviewer-eval.md' }, { path: 'a/preview.md' },
  ];
  assert.equal(reviewDocuments(files).length, 8);
});

// ----- AC-2: the topics that must have a page -----

const TOPICS = {
  'idempotence': 'architecture/concepts/idempotence.md',
  'transactions and locking': 'architecture/patterns/transaction-handling.md',
  'event sourcing principles and aggregates': 'architecture/concepts/event-sourcing.md',
  'order tree handling': 'domain/concepts/order-tree.md',
  'Kafka clients, retry and dead-letter topics; messaging': 'architecture/patterns/kafka-messaging.md',
  'core architecture': 'framework/core-architecture.md',
  'CQRS': 'framework/cqrs.md',
  'command API': 'domain/interfaces/command-api.md',
  'query API': 'domain/interfaces/query-api.md',
  'state machine': 'framework/state-machine.md',
  'validations': 'framework/validation-engine.md',
  'task orchestrator and pipelines': 'framework/task-orchestrator.md',
  'event log': 'framework/event-log.md',
};

test('every required topic has one page', () => {
  assert.equal(new Set(Object.values(TOPICS)).size, Object.keys(TOPICS).length);
  const problems = Object.entries(TOPICS).flatMap(([topic, path]) => {
    if (!page(path)) return [`${topic}: ${path} is missing`];
    const index = page(join(path, '..', 'index.md'));
    return index?.body.includes(`(${basename(path)})`) ? [] : [`${topic}: ${path} is not linked from its index`];
  });
  assert.deepEqual(problems, []);
});

// ----- AC-3: pages name only classes that exist -----

/** Pages about code in the sibling repositories (knowledge-server, developer-cockpit); their classes are not here. */
const OTHER_REPOSITORIES = new Set([
  'tools/knowledge-server.md', 'tools/kb-explorer.md', 'tools/developer-cockpit.md',
  'capabilities/knowledge-services.md', 'semantic-layer/knowledge-graph.md', 'semantic-layer/semantic-suggestions.md',
  'semantic-layer/schema-and-constraints.md', 'semantic-layer/knowledge-base-strategy.md',
]);
const isElsewhere = ({ path }) => OTHER_REPOSITORIES.has(path) || /\/(FR-033|FR-035|FR-04[5-8]|NFR-009)-/.test(path);
/** Planned work may name what is not built yet. */
const isPlanned = ({ fm }) => fm?.type === 'Concept Paper' || fm?.maturity === 'planned' || fm?.implementation === 'not-implemented';

/** Classes of libraries that the code uses without naming them. */
const LIBRARY = ['TopicNameStrategy'];

/**
 * Compound class names (OrderEventAppender, JPAOrder, also qualified or in a path) in code spans, and the types that
 * Java samples declare.
 */
export function classNames(body) {
  const names = new Set();
  for (const [, code] of body.matchAll(/^```java\b[^\n]*\n([\s\S]*?)^```/gm)) {
    for (const m of code.matchAll(/\b(?:class|interface|record|enum)\s+([A-Z]\w+)/g)) names.add(m[1]);
  }
  const prose = body.replace(/^```[\s\S]*?^```/gm, '');
  for (const [, span] of prose.matchAll(/`([^`\n]+)`/g)) {
    for (const m of span.matchAll(/(?<![\w-])([A-Z][a-z0-9]+(?:[A-Z][a-z0-9]*)+|[A-Z]{2,}[a-z]\w*)(?![\w-])/g)) names.add(m[1]);
  }
  return [...names];
}

/** A line comment starts a line or follows a space, so that `http://` in a string stays. */
export const withoutComments = (code) => code.replace(/\/\*[\s\S]*?\*\//g, ' ').replace(/(^|\s)\/\/.*$/gm, '$1');

/** Every identifier in the source of this repository, plus file names. Documentation, comments and applied changelogs do not count. */
function sourceIdentifiers() {
  const r = spawnSync('git', ['ls-files', '--cached', '--others', '--exclude-standard'], { cwd: REPO, encoding: 'utf8', maxBuffer: 1 << 26 });
  assert.equal(r.status, 0, r.stderr);
  const source = /\.(java|kt|tsx?|m?js|avsc|ya?ml|gradle|sql|json|ps1|sh|properties|xml|cs|conf|alloy)$/;
  const notSource = /^(oms-knowledge-base|specs|openwiki|tools\/(okf-check|retrieval-evals|agent-evals))\/|package-lock\.json$/;
  const nameOnly = /^oms-core\/src\/main\/resources\/db\/changelog\//;
  const words = new Set(LIBRARY);
  for (const f of r.stdout.split('\n')) {
    if (!source.test(f) || notSource.test(f) || !existsSync(join(REPO, f))) continue;
    words.add(basename(f).replace(/\..*$/, ''));
    words.add(basename(f));
    if (nameOnly.test(f)) continue;
    const text = readFileSync(join(REPO, f), 'utf8');
    for (const m of (/\.(java|kt|tsx?|m?js|gradle)$/.test(f) ? withoutComments(text) : text).matchAll(/[A-Za-z_]\w*/g)) words.add(m[0]);
  }
  return words;
}

export function unknownClasses(files, known) {
  return files.filter((f) => f.body !== undefined && f.path !== 'log.md' && !isElsewhere(f) && !isPlanned(f))
    .flatMap((f) => classNames(f.body).filter((n) => !known.has(n)).map((n) => `${f.path}: ${n}`));
}

test('pages name only classes that exist', () => {
  const known = sourceIdentifiers();
  assert.ok(known.has('OutboxRelay') && known.has('ExchangeEngine') && !known.has('OrderValidationEngineFactory'), 'the identifier scan is broken');
  assert.deepEqual(unknownClasses(FILES, known), []);
});

test('an invented class is found in a sample and in prose; planned pages are exempt', () => {
  const body = 'Uses `OrderWizard#run` and `KnownThing`.\n```java\npublic class MadeUp { OtherLib x; }\n```\n';
  const known = new Set(['KnownThing']);
  assert.deepEqual(unknownClasses([{ path: 'a.md', fm: {}, body }], known), ['a.md: MadeUp', 'a.md: OrderWizard']);
  assert.deepEqual(unknownClasses([{ path: 'index.md', fm: null, body: '`OrderWizard`' }], known), ['index.md: OrderWizard']);
  assert.deepEqual(unknownClasses([{ path: 'a.md', fm: { type: 'Concept Paper' }, body }], known), []);
});

test('a class that only a comment names does not count as existing', () => {
  assert.equal(withoutComments('/** {@link Gone} */\nclass A { // Gone too\n  String u = "http://x"; }').replace(/\s+/g, ' ').trim(), 'class A { String u = "http://x"; }');
});

test('class names are found with an acronym in front, qualified and in a path', () => {
  assert.deepEqual(classNames('`JPAOrderWizard`, `org.omslab.core.OrderWizard`, `service/PathWizard`, `MarketView.tsx`, `HTTP`, `Order`, `X-Request-Id`'),
    ['JPAOrderWizard', 'OrderWizard', 'PathWizard', 'MarketView']);
});

// ----- AC-4: the debt register -----

const REGISTER = 'architecture/technical-debt/technical-debt-register.md';

/** A path, a file name, or a class with or without a member; of `Class.member` both must exist. */
function placeExists(place, known, exists) {
  if (exists(place) || known.has(place)) return true;
  if (/\/|\.(java|ya?ml|json|tsx?|m?js|sql|gradle|ps1|avsc|alloy|md)$/.test(place)) return false;
  return place.replace(/\(.*$/, '').split(/[.#]/).every((part) => known.has(part));
}

/** Problems of the register: rows are | TD-n | H/M/L | debt | where | impact | fix |. */
export function registerProblems(body, known, exists) {
  const problems = [];
  // every row of a table but its header and separator is an entry
  const lines = body.split('\n');
  const rows = lines.filter((l, i) => l.startsWith('|') && !/^\|[\s|:-]+$/.test(l) && !/^\|[\s|:-]+$/.test(lines[i + 1] ?? ''));
  if (!rows.length) problems.push('no entries');
  for (const row of rows) {
    // a pipe inside a code span or escaped is text, not a cell border
    const cells = row.replace(/`[^`]*`/g, (c) => c.replaceAll('|', '¦')).split(/(?<!\\)\|/).slice(1, -1).map((c) => c.trim());
    const [id, severity, debt, where, impact, fix] = cells;
    if (!/^TD-\d+$/.test(id)) problems.push(`${id}: not an id`);
    if (cells.length !== 6) { problems.push(`${id}: ${cells.length} columns`); continue; }
    if (!['H', 'M', 'L'].includes(severity)) problems.push(`${id}: severity ${severity}`);
    if (!debt || !impact || !fix) problems.push(`${id}: empty column`);
    const places = [...where.matchAll(/`([^`]+)`/g)].map((m) => m[1]);
    if (!places.length) problems.push(`${id}: no place in the repository`);
    for (const p of places) if (!placeExists(p, known, exists)) problems.push(`${id}: ${p} is not in the repository`);
  }
  const ids = rows.map((r) => r.match(/TD-\d+/)?.[0]).filter(Boolean);
  for (const id of ids.filter((x, i) => ids.indexOf(x) !== i)) problems.push(`${id}: twice`);
  for (const h of body.matchAll(/^#+ .*\b(resolved|closed|findings)\b.*$/gim)) problems.push(`section "${h[0]}"`);
  return problems;
}

test('debt register holds only open debt', () => {
  const known = sourceIdentifiers();
  assert.deepEqual(registerProblems(page(REGISTER).body, known, (p) => existsSync(join(REPO, p))), []);
});

test('an incomplete or resolved debt entry is found', () => {
  const body = '| TD-1 | H | a | `OutboxRelay` | b | c |\n| TD-2 | X | a | `Gone` | | c |\n\n## Resolved\n';
  assert.deepEqual(registerProblems(body, new Set(['OutboxRelay']), () => false),
    ['TD-2: severity X', 'TD-2: empty column', 'TD-2: Gone is not in the repository', 'section "## Resolved"']);
});

test('a badly written debt id and a stale place next to a good one are found', () => {
  const body = '| # | Sev | Debt | Where | Impact | Fix |\n|---|---|---|---|---|---|\n'
    + '| TD-1  | X | a | `OutboxRelay`, `gone/x.java` | b | c |\n| **TD-3** | H | a | nothing | b | c |\n'
    + '| ~~TD-4~~ | H | a | `OutboxRelay.gone`, `OutboxRelay.java` | b | c |\n';
  assert.deepEqual(registerProblems(body, new Set(['OutboxRelay']), () => false),
    ['TD-1: severity X', 'TD-1: gone/x.java is not in the repository', '**TD-3**: not an id', '**TD-3**: no place in the repository',
      '~~TD-4~~: not an id', '~~TD-4~~: OutboxRelay.gone is not in the repository', '~~TD-4~~: OutboxRelay.java is not in the repository']);
});

// ----- AC-7: suggestions for the semantic layer -----

const SUGGESTION_COLUMNS = ['#', 'Change', 'Server feature', 'Server change', 'Check'];

test('semantic suggestions are complete', () => {
  const doc = page('semantic-layer/semantic-suggestions.md');
  assert.ok(doc, 'semantic-layer/semantic-suggestions.md is missing');
  const rows = doc.body.split('\n').filter((l) => l.startsWith('|')).map((l) => l.split(/(?<!\\)\|/).slice(1, -1).map((c) => c.trim()));
  const start = rows.findIndex((r) => SUGGESTION_COLUMNS.every((c, i) => r[i] === c));
  assert.ok(start >= 0, `no table with the columns ${SUGGESTION_COLUMNS.join(', ')}`);
  const items = rows.slice(start + 2).filter((r) => /^\d+$/.test(r[0]));
  assert.ok(items.length >= 5, `${items.length} suggestions`);
  // in rank order; the number of a suggestion that was carried out is not used again
  const ranks = items.map((r) => Number(r[0]));
  assert.ok(ranks.every((n, i) => Number.isInteger(n) && n > (ranks[i - 1] ?? 0)), `not in rank order: ${ranks.join(', ')}`);
  assert.deepEqual(items.filter((r) => r.length !== 5 || r.some((c) => !c)).map((r) => r[0]), [], 'suggestions with an empty column');
});

// ----- typed relations of the pages (SPEC-0185) -----

const EDGES = checkBundle(KB).relations;
const typeOf = (path) => page(path)?.fm?.type;

/** Pages that no relation fits, with the reason. */
const UNRELATED_EXEMPT = new Map([
  ['delivery/testing.md', 'how the code is tested: no capability, and no decision covers it'],
]);

test('every page that can have a relation has one', () => {
  const related = new Set(EDGES.flatMap((e) => [e.source, e.target]));
  const unrelated = FILES.filter((f) => RELATED_TYPES.includes(f.fm?.type) && !related.has(f.path)).map((f) => f.path);
  assert.deepEqual(unrelated, [...UNRELATED_EXEMPT.keys()], 'pages without a relation, against the exemptions');

  const targets = (name) => new Set(EDGES.filter((e) => e.name === name).map((e) => e.target));
  const decided = targets('decidedBy');
  assert.deepEqual(FILES.filter((f) => f.fm?.type === 'Decision' && !decided.has(f.path)).map((f) => f.path), [], 'decisions that no page names');

  const specified = targets('specifies');
  const provided = new Set(EDGES.filter((e) => e.name === 'dependsOn' && typeOf(e.target) === 'Component').map((e) => e.source));
  const built = FILES.filter((f) => f.fm?.type === 'Capability' && f.fm.maturity !== 'planned').map((f) => f.path);
  assert.ok(built.length > 15, `${built.length} built capabilities`);
  assert.deepEqual(built.filter((p) => !specified.has(p) && !provided.has(p)), [], 'built capabilities without a specification or a component');
});

test('a capability leads to its specification and to the decision', () => {
  const specs = EDGES.filter((e) => e.name === 'specifies' && e.target === 'capabilities/order-cancellation.md').map((e) => e.source);
  assert.ok(specs.includes('domain/concepts/order-lifecycle.md'), specs.join(', '));
  const decisions = EDGES.filter((e) => e.source === 'domain/concepts/order-lifecycle.md' && e.name === 'decidedBy').map((e) => typeOf(e.target));
  assert.ok(decisions.length > 0 && decisions.every((t) => t === 'Decision'), decisions.join(', '));
});

test('the relation and review rules are documented', () => {
  const conventions = page('okf-conventions.md').body;
  const cells = (line) => line.split('|').slice(1, -1).map((c) => c.trim());
  const names = (cell) => cell.split(',').map((t) => t.trim());
  const rows = conventions.split('\n').filter((l) => /^\| `(\w+)` \|/.test(l)).map(cells)
    .filter((r) => r.length === 4 && Object.hasOwn(RELATIONS, r[0].replace(/`/g, '')));
  const documented = Object.fromEntries(rows.map(([name, , from, to]) => [name.replace(/`/g, ''), { from: names(from), to: names(to) }]));
  assert.deepEqual(documented, RELATIONS, 'the table in okf-conventions.md, against RELATIONS of okf-check');
  assert.match(conventions, /Only a person adds a `human:` entry/);

  const server = page('tools/knowledge-server.md').body;
  assert.match(server, /KB_RELATION_KEYS=capability,actors/);
  for (const name of ['EMBEDDINGS_PROVIDER', 'EMBEDDINGS_MODEL', 'OPENROUTER_API_KEY', 'OPENROUTER_DATA_COLLECTION']) {
    assert.ok(server.includes(`\`${name}\``), `tools/knowledge-server.md does not document ${name}`);
  }
  assert.match(server, /every search query[^.]*sent[^.]*OpenRouter/s);

  const outdated = /no relation is active|no typed relations are active|has no typed relations|relations are off|no( OMS)? page has a `relations` block|OMS-UNVERIFIED/i;
  assert.deepEqual(FILES.filter((f) => f.path !== 'log.md' && outdated.test((f.body ?? '').replace(/\s+/g, ' '))).map((f) => f.path), [], 'pages that describe the state before SPEC-0185');
});
