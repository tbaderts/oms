#!/usr/bin/env node
// SPEC-0091: reads oms-core's JUnit XML results of the `test` and `integrationTest` tasks and checks
// the split and its timings against a baseline.
//
//   node oms-core/scripts/test-split-report.mjs [--tasks test,integrationTest] [--baseline <tsv>]
//        [--slow-limit 240] [--unit-limit 180] [--it-limit 750] [--results <dir>]
//
// Checks, each printed as PASS or FAIL (exit 0 only when all pass):
//   - no failed or errored test; no skipped test except the opt-in load suite (ALLOWED_SKIPS);
//   - with --baseline and both tasks: every baseline test method ran exactly once across the two
//     tasks (AC-2), and the methods that took 2 s or more in the baseline took at most
//     --slow-limit seconds in total (AC-6);
//   - wall time of `test` < --unit-limit seconds (AC-5) and of `integrationTest` <= --it-limit (AC-7),
//     from the first suite's start to the last suite's end in each task's XML.
// The baseline is a TSV of "<class>#<method>\t<seconds>" lines, as saved from the 2026-12-03 run.

import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const ALLOWED_SKIPS = new Set([
    // SPEC-0047: runs only with OMS_LOAD_SUITE=true; skipped in the baseline too.
    'org.example.oms.load.LoadSuiteRunnerTest#runsScriptedFlowAndWritesReport()',
]);
const SLOW_THRESHOLD = 2;

const args = parseArgs(process.argv.slice(2));
if (args.help) {
    console.log(fs.readFileSync(fileURLToPath(import.meta.url), 'utf8')
        .split('\n').filter((l) => l.startsWith('//')).map((l) => l.slice(3)).join('\n'));
    process.exit(0);
}
const here = path.dirname(fileURLToPath(import.meta.url));
const resultsDir = args.results ?? path.join(here, '..', 'build', 'test-results');
const tasks = (args.tasks ?? 'test,integrationTest').split(',');
const limits = {
    slow: Number(args['slow-limit'] ?? 240),
    unit: Number(args['unit-limit'] ?? 180),
    it: Number(args['it-limit'] ?? 750),
};

const checks = [];
const check = (name, pass, detail) => {
    checks.push(pass);
    console.log(`  [${pass ? 'PASS' : 'FAIL'}] ${name}${detail ? ' ' + detail : ''}`);
};

const runs = {};
for (const task of tasks) {
    runs[task] = readTask(path.join(resultsDir, task));
    const r = runs[task];
    console.log(`${task}: ${r.suites} suites, ${r.cases.length} test cases, wall ${r.wall.toFixed(0)} s`);
}

const all = Object.values(runs).flatMap((r) => r.cases);
const failed = all.filter((c) => c.failed);
check('no failed or errored test', failed.length === 0, failed.slice(0, 10).map((c) => c.key).join(', '));
const skipped = all.filter((c) => c.skipped);
const badSkips = skipped.filter((c) => !ALLOWED_SKIPS.has(c.key));
check('no skipped test except the opt-in load suite', badSkips.length === 0,
    `(skipped: ${skipped.map((c) => c.key).join(', ') || 'none'})`);

if (runs.test) {
    check(`test wall time < ${limits.unit} s (AC-5)`, runs.test.wall < limits.unit, `${runs.test.wall.toFixed(0)} s`);
}
if (runs.integrationTest) {
    check(`integrationTest wall time <= ${limits.it} s (AC-7)`, runs.integrationTest.wall <= limits.it,
        `${runs.integrationTest.wall.toFixed(0)} s`);
}

if (args.baseline && runs.test && runs.integrationTest) {
    const baseline = fs.readFileSync(args.baseline, 'utf8').trim().split(/\r?\n/).map((line) => {
        const [key, seconds] = line.split('\t');
        return { key, seconds: Number(seconds) };
    });
    const count = new Map();
    const time = new Map();
    for (const c of all) {
        count.set(c.key, (count.get(c.key) ?? 0) + 1);
        time.set(c.key, (time.get(c.key) ?? 0) + c.time);
    }
    // A key can repeat: parameterized tests report display names such as "[1] state = NEW", and two
    // methods of a class can share them. Each key must run as often as it did in the baseline.
    const expected = new Map();
    for (const b of baseline) {
        expected.set(b.key, (expected.get(b.key) ?? 0) + 1);
    }
    const keys = [...expected.keys()];
    const missing = keys.filter((k) => (count.get(k) ?? 0) < expected.get(k)).map((key) => ({ key }));
    const duplicated = keys.filter((k) => (count.get(k) ?? 0) > expected.get(k)).map((key) => ({ key }));
    check(`every one of the ${baseline.length} baseline test cases ran exactly as often as in the baseline (AC-2)`,
        missing.length === 0 && duplicated.length === 0,
        `missing ${missing.length}${missing.length ? ' (' + missing.slice(0, 10).map((b) => b.key).join(', ') + ')' : ''}, `
        + `duplicated ${duplicated.length}${duplicated.length ? ' (' + duplicated.slice(0, 10).map((b) => b.key).join(', ') + ')' : ''}`);

    const slow = baseline.filter((b) => b.seconds >= SLOW_THRESHOLD);
    const before = slow.reduce((sum, b) => sum + b.seconds, 0);
    const after = slow.reduce((sum, b) => sum + (time.get(b.key) ?? 0), 0);
    check(`the ${slow.length} baseline tests of ${SLOW_THRESHOLD} s or more take <= ${limits.slow} s (AC-6)`,
        after <= limits.slow, `${after.toFixed(1)} s, baseline ${before.toFixed(1)} s`);
    const rows = slow.map((b) => ({ key: b.key, before: b.seconds, after: time.get(b.key) ?? 0 }))
        .sort((a, b) => b.after - a.after);
    console.log('    slowest now (baseline → now):');
    for (const row of rows.slice(0, 15)) {
        console.log(`      ${row.before.toFixed(1).padStart(5)} → ${row.after.toFixed(1).padStart(5)}  ${row.key.replace('org.example.', '')}`);
    }
}

process.exit(checks.every(Boolean) ? 0 : 1);

function readTask(dir) {
    if (!fs.existsSync(dir)) {
        console.error(`No results in ${dir}: run the task first.`);
        process.exit(2);
    }
    const cases = [];
    let start = Infinity;
    let end = -Infinity;
    let suites = 0;
    for (const file of fs.readdirSync(dir).filter((f) => f.startsWith('TEST-') && f.endsWith('.xml'))) {
        const xml = fs.readFileSync(path.join(dir, file), 'utf8');
        const suite = xml.match(/<testsuite [^>]*>/)?.[0] ?? '';
        const timestamp = attr(suite, 'timestamp');
        if (timestamp) {
            const t0 = Date.parse(timestamp.endsWith('Z') ? timestamp : timestamp + 'Z') / 1000;
            start = Math.min(start, t0);
            end = Math.max(end, t0 + Number(attr(suite, 'time') ?? 0));
        }
        suites++;
        for (const m of xml.matchAll(/<testcase ([^>]*?)(\/>|>([\s\S]*?)<\/testcase>)/g)) {
            const body = m[3] ?? '';
            cases.push({
                key: `${attr(m[1], 'classname')}#${attr(m[1], 'name')}`,
                time: Number(attr(m[1], 'time') ?? 0),
                failed: /<failure|<error/.test(body),
                skipped: /<skipped/.test(body),
            });
        }
    }
    return { cases, suites, wall: suites ? end - start : 0 };
}

function attr(tag, name) {
    return tag.match(new RegExp(`${name}="([^"]*)"`))?.[1];
}

function parseArgs(argv) {
    const out = {};
    for (let i = 0; i < argv.length; i++) {
        const a = argv[i];
        if (a === '--help' || a === '-h') out.help = true;
        else if (a.startsWith('--')) out[a.slice(2)] = argv[++i];
    }
    return out;
}
