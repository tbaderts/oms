#!/usr/bin/env node
// What three habits of a fill's database work cost (SPEC-0144 AC-7, finding R-21): the update of every
// column of the order, the indexes of order_events, and sending the statements one by one.
//
// It captures the statements of a real fill from the Postgres log, then compares each habit with its
// alternative under pgbench, on copies of the tables in the schema write_cost_profile. It changes no table
// of the OMS. At the end, also after an error or Ctrl-C, it resets the logging and drops the schema.
import { execFileSync } from 'node:child_process';
import { readFileSync, writeFileSync } from 'node:fs';
import { pathToFileURL } from 'node:url';

const USAGE = `Usage: node scripts/write-cost-db.mjs --fill-ms <ms> [options]

  --fill-ms    the mean time of a fill, to give the shares
  --seconds    per pgbench run (30); there are 18 runs
  --mc         the Mission Control server that sends the five orders of the capture (http://127.0.0.1:8099)
  --save-log   keeps the captured Postgres log in this file
  --log        uses such a file instead of capturing
  --container  the Postgres container (postgres)
  --user, --db the database to use (postgres, postgres)

Run it on an otherwise quiet development stack: the capture logs every statement for some seconds.`;

const SCHEMA = 'write_cost_profile';
const CLIENTS = 8;
const REPETITIONS = 3;
/** The columns ApplyFill changes; Hibernate updates all of them. */
const FILL_COLUMNS = ['avg_px', 'cum_qty', 'leaves_qty', 'notional', 'state', 'transact_time', 'version'];
const CHANGE_FROM = 0.05;

export const verdict = (share) => (share >= CHANGE_FROM ? 'change' : 'leave');

/** The executed statements of a Postgres log written with log_min_duration_statement = 0, by backend. */
export function parseLog(text) {
  const entries = [];
  for (const line of text.split('\n')) {
    const m = /^\S+ \S+ \S+ \[(\d+)\] (\w+): {1,2}(.*)$/.exec(line);
    if (m) entries.push({ pid: m[1], level: m[2], text: m[3] });
    else if (line.startsWith('\t') && entries.length) entries.at(-1).text += ` ${line.trim()}`;
  }
  const byPid = new Map();
  for (const { pid, level, text: t } of entries) {
    if (!byPid.has(pid)) byPid.set(pid, []);
    const statements = byPid.get(pid);
    if (level === 'LOG') {
      const m = /^duration: [\d.]+ ms {1,2}(parse|bind|execute|statement)(?: [^:]+)?: (.*)$/s.exec(t);
      if (m) statements.push({ sql: m[2].trim(), params: [], ran: m[1] === 'execute' || m[1] === 'statement' });
    } else if (level === 'DETAIL' && statements.length && /^parameters: /i.test(t)) {
      statements.at(-1).params = parameters(t);
    }
  }
  return [...byPid.values()].map((all) => all.filter((s) => s.ran).map(({ sql, params }) => ({ sql, params })));
}

function parameters(detail) {
  const params = [];
  for (const m of detail.matchAll(/\$(\d+) = (?:NULL|'((?:[^']|'')*)')/g)) params[Number(m[1]) - 1] = m[2] === undefined ? null : m[2].replaceAll("''", "'");
  return params;
}

/** The transactions that insert an execution, without their BEGIN and COMMIT. */
export function fillTransactions(backends) {
  const fills = [];
  for (const statements of backends) {
    let open = null;
    for (const s of statements) {
      if (/^begin\b/i.test(s.sql)) open = [];
      else if (/^commit\b/i.test(s.sql)) {
        if (open?.some((o) => /^insert into executions\b/i.test(o.sql))) fills.push(open);
        open = null;
      } else if (/^rollback\b/i.test(s.sql)) open = null;
      else open?.push(s);
    }
  }
  return fills;
}

/** The transaction as a pgbench script that rolls back, so that it can be repeated. */
export function pgbenchScript(statements, { pipeline }) {
  const variables = {};
  const lines = statements.map(({ sql, params }, i) =>
    `${sql.replace(/\$(\d+)/g, (_, n) => {
      const value = params[n - 1];
      if (value === null || value === undefined) return 'NULL';
      variables[`s${i}p${n}`] = value;
      return `:s${i}p${n}`;
    })};`,
  );
  const body = ['BEGIN;', ...lines, 'ROLLBACK;'];
  return { script: `${(pipeline ? ['\\startpipeline', ...body, '\\endpipeline'] : body).join('\n')}\n`, variables };
}

const median = (values) => [...values].sort((a, b) => a - b)[Math.floor(values.length / 2)];

class Database {
  constructor(o) {
    this.o = o;
  }

  /** Without the wait for the commit's flush: it is the same in both variants and would hide their difference. */
  exec(args, input) {
    return execFileSync('docker', ['exec', '-i', '-e', `PGOPTIONS=-c search_path=${SCHEMA},public -c synchronous_commit=off -c client_min_messages=warning`, this.o.container, ...args], { encoding: 'utf8', input, maxBuffer: 1 << 28 });
  }

  /** One psql session; each statement is its own transaction, as ALTER SYSTEM and VACUUM need. */
  sql(text) {
    return this.exec(['psql', '-U', this.o.user, '-d', this.o.db, '-v', 'ON_ERROR_STOP=1', '-qAt'], text).trim();
  }

  /** The average latency in ms of the script under pgbench. */
  bench(name, { script, variables = {} }, clients = CLIENTS) {
    const file = `/tmp/${SCHEMA}_${name}.sql`;
    this.exec(['sh', '-c', `cat > ${file}`], script);
    const defines = Object.entries(variables).flatMap(([k, v]) => ['-D', `${k}=${v}`]);
    const out = this.exec(['pgbench', '-U', this.o.user, '-d', this.o.db, '-n', '-M', 'prepared', '-c', String(clients), '-j', String(Math.min(clients, 4)), '-T', String(this.o.seconds), ...defines, '-f', file]);
    this.exec(['rm', '-f', file]);
    const failed = Number(/number of failed transactions: (\d+)/.exec(out)?.[1] ?? 0);
    const latency = Number(/latency average = ([\d.]+) ms/.exec(out)?.[1]);
    if (!latency || failed) throw new Error(`pgbench ${name}: ${out}`);
    return latency;
  }
}

/** Alternates the two variants and returns the median latency of each. */
function compare(db, name, today, alternative, clients) {
  const runs = { today: [], alternative: [] };
  for (let i = 0; i < REPETITIONS; i++) {
    runs.today.push(db.bench(`${name}_today`, today, clients));
    runs.alternative.push(db.bench(`${name}_alternative`, alternative, clients));
    console.error(`${name} ${i + 1}/${REPETITIONS}: ${runs.today.at(-1)} ms today, ${runs.alternative.at(-1)} ms with the alternative`);
  }
  return { today: median(runs.today), alternative: median(runs.alternative), runs };
}

/** Five orders at one a second through Mission Control, with every statement in the Postgres log. */
async function capture(db, o) {
  const since = new Date().toISOString();
  try {
    db.sql('ALTER SYSTEM SET log_min_duration_statement = 0;\nSELECT pg_reload_conf();');
    const res = await fetch(`${o.mc}/mc/runs`, { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify({ rate: 1, durationSec: 5, label: 'write-cost capture' }) });
    if (res.status !== 201) throw new Error(`Mission Control refused the capture run: ${await res.text()}`);
    const { runId } = await res.json();
    for (;;) {
      await new Promise((r) => setTimeout(r, 1000));
      const { summary } = await (await fetch(`${o.mc}/mc/runs/${runId}`)).json();
      if (summary.status === 'FAILED') throw new Error(`the capture run failed: ${summary.failure}`);
      if (summary.status === 'STOPPED' || summary.status === 'COMPLETED') break;
    }
  } finally {
    resetLogging(db);
  }
  return execFileSync('sh', ['-c', `docker logs --since "$1" "$2" 2>&1`, 'sh', since, o.container], { encoding: 'utf8', maxBuffer: 1 << 30 });
}

function resetLogging(db) {
  db.sql('ALTER SYSTEM RESET log_min_duration_statement;\nSELECT pg_reload_conf();');
}

const columnsOf = (db, table) => db.sql(`SELECT attname FROM pg_attribute WHERE attrelid = '${table}'::regclass AND attnum > 0 AND NOT attisdropped ORDER BY attnum;`).split('\n');

/** The order update of the fill, on two copies of orders with the ids 1 to n. */
function updateComparison(db, fill) {
  const update = fill.find((s) => /^update orders set /i.test(s.sql));
  if (!update) throw new Error('the captured fill does not update orders');
  const assigned = /^update orders set (.*) where /i.exec(update.sql)[1].split(',').map((a) => a.split('=')[0].trim());
  const missing = FILL_COLUMNS.filter((c) => !assigned.includes(c));
  if (missing.length) throw new Error(`the order update has no column ${missing.join(', ')}`);
  for (const t of ['orders_all', 'orders_changed']) {
    const rest = columnsOf(db, 'public.orders').filter((c) => c !== 'id').join(',');
    db.sql(`CREATE TABLE ${SCHEMA}.${t} (LIKE public.orders INCLUDING ALL);
      INSERT INTO ${SCHEMA}.${t} (id,${rest}) SELECT row_number() OVER (ORDER BY id),${rest} FROM public.orders;
      VACUUM ANALYZE ${SCHEMA}.${t};`);
  }
  const n = db.sql(`SELECT count(*) FROM ${SCHEMA}.orders_all;`);
  // Indexed columns keep their value in both variants: a fill changes none of the keys.
  const indexed = new Set(db.sql(`SELECT DISTINCT a.attname FROM pg_index i JOIN pg_attribute a ON a.attrelid = i.indrelid AND a.attnum = ANY (i.indkey) WHERE i.indrelid = '${SCHEMA}.orders_all'::regclass;`).split('\n'));
  const variant = (table, columns) => {
    const variables = {};
    const set = columns.map((c) => {
      const value = update.params[assigned.indexOf(c)];
      if (indexed.has(c)) return `${c}=${c}`;
      if (value === null || value === undefined) return `${c}=NULL`;
      variables[`p_${c}`] = value;
      return `${c}=:p_${c}`;
    });
    return { script: `\\set id random(1, ${n})\nUPDATE ${table} SET ${set.join(',')} WHERE id = :id;\n`, variables };
  };
  return { rows: Number(n), ...compare(db, 'update', variant('orders_all', assigned), variant('orders_changed', FILL_COLUMNS)) };
}

/** An insert of a fill's event with every index and the key trigger, against the primary key only. */
function indexComparison(db) {
  const columns = columnsOf(db, 'public.order_events');
  db.sql(`CREATE TABLE ${SCHEMA}.events_all (LIKE public.order_events INCLUDING ALL);
    CREATE TABLE ${SCHEMA}.events_pk (LIKE public.order_events INCLUDING DEFAULTS);
    CREATE TABLE ${SCHEMA}.event_keys (LIKE public.order_event_keys INCLUDING ALL);
    INSERT INTO ${SCHEMA}.events_all SELECT * FROM public.order_events;
    INSERT INTO ${SCHEMA}.events_pk SELECT * FROM public.order_events;
    INSERT INTO ${SCHEMA}.event_keys SELECT * FROM public.order_event_keys;
    ALTER TABLE ${SCHEMA}.events_pk ADD PRIMARY KEY (id, time_stamp);
    CREATE FUNCTION ${SCHEMA}.record_key() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN INSERT INTO ${SCHEMA}.event_keys (order_id, order_version, command_id) VALUES (NEW.order_id, NEW.version, NEW.command_id); RETURN NULL; END $$;
    CREATE TRIGGER record_key AFTER INSERT ON ${SCHEMA}.events_all FOR EACH ROW EXECUTE FUNCTION ${SCHEMA}.record_key();
    CREATE TABLE ${SCHEMA}.fill_events AS SELECT row_number() OVER () AS n, e.* FROM public.order_events e WHERE e.exec_id IS NOT NULL;
    ALTER TABLE ${SCHEMA}.fill_events ADD PRIMARY KEY (n);
    CREATE SEQUENCE ${SCHEMA}.event_ids START 1000000000 CACHE 50;
    VACUUM ANALYZE ${SCHEMA}.events_all, ${SCHEMA}.events_pk, ${SCHEMA}.event_keys, ${SCHEMA}.fill_events;`);
  const n = db.sql(`SELECT count(*) FROM ${SCHEMA}.fill_events;`);
  if (n === '0') throw new Error('the database holds no fill events');
  const value = { id: "nextval('event_ids')", version: "nextval('event_ids')", command_id: 'CASE WHEN command_id IS NULL THEN NULL ELSE gen_random_uuid()::text END' };
  const insert = (table) => ({ script: `\\set n random(1, ${n})\nINSERT INTO ${table} (${columns.join(',')}) SELECT ${columns.map((c) => value[c] ?? c).join(',')} FROM fill_events WHERE n = :n;\n` });
  return { rows: Number(db.sql(`SELECT count(*) FROM ${SCHEMA}.events_pk;`)), ...compare(db, 'indexes', insert('events_all'), insert('events_pk')) };
}

/**
 * The statements of the fill one by one, against the same statements in one pipeline. They run on copies
 * named like the tables, found first through the search path. Every repetition locks the same order, so
 * there is one client.
 */
function pipelineComparison(db, fill) {
  const all = fill.map((s) => s.sql).join('\n');
  const tables = new Set([...all.matchAll(/\b(?:from|into|update|join) ([a-z_]+)\b/gi)].map((m) => m[1].toLowerCase()).filter((t) => t !== 'of'));
  const inserted = new Set([...all.matchAll(/\binsert into ([a-z_]+)/gi)].map((m) => m[1].toLowerCase()));
  const real = db.sql(`SELECT relname FROM pg_class WHERE relnamespace = 'public'::regnamespace AND relkind IN ('r', 'p');`).split('\n').filter((t) => tables.has(t));
  for (const t of real) {
    db.sql(`CREATE TABLE ${SCHEMA}.${t} (LIKE public.${t} INCLUDING ALL);`);
    // The fill is already in the database: without its order's rows the inserts would meet their own keys.
    const keep = inserted.has(t) ? ` WHERE order_id NOT IN (${orderIds(fill)})` : '';
    db.sql(`INSERT INTO ${SCHEMA}.${t} SELECT * FROM public.${t}${keep};\nVACUUM ANALYZE ${SCHEMA}.${t};`);
  }
  if (real.includes('order_events')) {
    db.sql(`CREATE TABLE ${SCHEMA}.order_event_keys (LIKE public.order_event_keys INCLUDING ALL);
      CREATE FUNCTION ${SCHEMA}.record_fill_key() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN INSERT INTO ${SCHEMA}.order_event_keys (order_id, order_version, command_id) VALUES (NEW.order_id, NEW.version, NEW.command_id); RETURN NULL; END $$;
      CREATE TRIGGER record_fill_key AFTER INSERT ON ${SCHEMA}.order_events FOR EACH ROW EXECUTE FUNCTION ${SCHEMA}.record_fill_key();`);
  }
  for (const s of new Set([...all.matchAll(/nextval\('([a-z_]+)'\)/gi)].map((m) => m[1]))) db.sql(`CREATE SEQUENCE ${SCHEMA}.${s} INCREMENT 50;`);
  return compare(db, 'pipeline', pgbenchScript(fill, { pipeline: false }), pgbenchScript(fill, { pipeline: true }), 1);
}

function orderIds(fill) {
  const ids = new Set();
  for (const s of fill) {
    const m = /^insert into \w+ \(([^)]*)\)/i.exec(s.sql);
    const i = m ? m[1].split(',').map((c) => c.trim()).indexOf('order_id') : -1;
    if (i >= 0 && s.params[i]) ids.add(s.params[i]);
  }
  return [...ids].map((id) => `'${id.replaceAll("'", "''")}'`).join(',');
}

function parse(argv) {
  const o = { container: 'postgres', user: 'postgres', db: 'postgres', seconds: 30, mc: 'http://127.0.0.1:8099' };
  for (let i = 0; i < argv.length; i += 2) {
    const key = { '--fill-ms': 'fillMs', '--seconds': 'seconds', '--mc': 'mc', '--save-log': 'saveLog', '--log': 'log', '--container': 'container', '--user': 'user', '--db': 'db' }[argv[i]];
    if (!key || argv[i + 1] === undefined) throw new Error(`unknown or incomplete option ${argv[i]}`);
    o[key] = argv[i + 1];
  }
  o.fillMs = Number(o.fillMs);
  if (!(o.fillMs > 0)) throw new Error('--fill-ms is required');
  return o;
}

async function main(argv) {
  if (argv.includes('--help')) return console.log(USAGE), 0;
  let o;
  try {
    o = parse(argv);
  } catch (e) {
    return console.error(`${e.message}\n\n${USAGE}`), 2;
  }
  const db = new Database(o);
  const cleanUp = () => {
    resetLogging(db);
    db.sql(`DROP SCHEMA IF EXISTS ${SCHEMA} CASCADE;`);
  };
  process.once('SIGINT', () => {
    cleanUp();
    process.exit(130);
  });
  try {
    const log = o.log ? readFileSync(o.log, 'utf8') : await capture(db, o);
    if (o.saveLog) writeFileSync(o.saveLog, log);
    const fills = fillTransactions(parseLog(log));
    if (!fills.length) throw new Error('no fill in the captured log');
    const count = median(fills.map((f) => f.length));
    const fill = fills.findLast((f) => f.length === count);
    console.log(`${fills.length} fills captured; statements per fill: median ${count}, ${Math.min(...fills.map((f) => f.length))} to ${Math.max(...fills.map((f) => f.length))}\n`);
    const kinds = new Map();
    for (const s of fill) {
      const kind = /^(insert into \w+|update \w+|select nextval\('\w+'\)|select\b.*?\bfrom \w+)/i.exec(s.sql)?.[0].replace(/^select (?!nextval).* from /i, 'select from ') ?? s.sql.slice(0, 60);
      kinds.set(kind, (kinds.get(kind) ?? 0) + 1);
    }
    for (const [kind, n] of kinds) console.log(`${String(n).padStart(3)} × ${kind}`);

    db.sql(`DROP SCHEMA IF EXISTS ${SCHEMA} CASCADE;\nCREATE SCHEMA ${SCHEMA};`);
    const rows = [
      ['Update of every column', `${CLIENTS} clients`, updateComparison(db, fill), fill.filter((s) => /^update orders /i.test(s.sql)).length],
      ['Indexes and key trigger of order_events', `${CLIENTS} clients`, indexComparison(db), fill.filter((s) => /^insert into order_events /i.test(s.sql)).length],
      ['Statements one by one', '1 client', pipelineComparison(db, fill), 1],
    ];
    console.log(`\nMedian of ${REPETITIONS} alternating runs of ${o.seconds} s; a fill takes ${o.fillMs} ms\n`);
    console.log('| Cost | Load | ms today | ms alternative | Difference | Times per fill | ms per fill | Share of a fill | Verdict |\n|---|---|---|---|---|---|---|---|---|');
    for (const [name, load, r, times] of rows) {
      const difference = r.today - r.alternative;
      const share = (difference * times) / o.fillMs;
      console.log(`| ${name} | ${load} | ${r.today} | ${r.alternative} | ${difference.toFixed(3)} | ${times} | ${(difference * times).toFixed(3)} | ${(share * 100).toFixed(1)}% | ${verdict(share)} |`);
    }
    console.log(`\nAll runs in ms: ${rows.map(([name, , r]) => `${name}: today ${r.runs.today.join(', ')}; alternative ${r.runs.alternative.join(', ')}`).join('. ')}`);
    return 0;
  } finally {
    cleanUp();
  }
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) process.exitCode = await main(process.argv.slice(2));
