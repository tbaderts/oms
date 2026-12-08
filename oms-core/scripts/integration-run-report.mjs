#!/usr/bin/env node
// SPEC-0113: reads oms-core's integrationTest JUnit XML results and checks the run against the
// ticket's limits and baseline.
//
//   node oms-core/scripts/integration-run-report.mjs [--results <dir>] [--baseline <tsv>]
//        [--context-limit 25] [--instance-limit 18] [--wall-limit 720] [--list-contexts]
//
// Checks, each printed as PASS or FAIL (exit 0 only when all pass):
//   - context starts: 'Started <name> in <s> seconds' lines in each suite's system-out. A
//     GradleWorkerMain line is an instance a test starts itself (SecondInstance, QueryInstance,
//     ReplayTarget); any other name is a cached test context. Each count is at most its limit (AC-4);
//   - wall time, from the first suite's start to the last suite's end, at most --wall-limit s (AC-5);
//   - with --baseline: every baseline case (class, test) ran exactly as often as in the baseline,
//     with no failure, error or skip; cases not in the baseline are listed, for information (AC-6);
//   - no automatic retry: oms-core/build.gradle has no test-retry plugin, retry block, maxRetries or
//     rerunFailingTestsCount, and oms-core/src/test has no @RetryingTest or junit-pioneer (AC-6).
// The baseline is the ticket's TSV: a "class\ttest\ttime_s" header, then one line per case, with
// names as they appear in the XML (entities not decoded).
// --list-contexts prints every start, in run order.

import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const args = parseArgs(process.argv.slice(2));
if (args.help) {
    console.log(fs.readFileSync(fileURLToPath(import.meta.url), 'utf8')
        .split('\n').filter((l) => l.startsWith('//')).map((l) => l.slice(3)).join('\n'));
    process.exit(0);
}
const here = path.dirname(fileURLToPath(import.meta.url));
const core = path.join(here, '..');
const resultsDir = args.results ?? path.join(core, 'build', 'test-results', 'integrationTest');
const limits = {
    contexts: Number(args['context-limit'] ?? 25),
    instances: Number(args['instance-limit'] ?? 18),
    wall: Number(args['wall-limit'] ?? 720),
};

const checks = [];
const check = (name, pass, detail) => {
    checks.push(pass);
    console.log(`  [${pass ? 'PASS' : 'FAIL'}] ${name}${detail ? ' ' + detail : ''}`);
};

const run = readResults(resultsDir);
const contexts = run.starts.filter((s) => s.name !== 'GradleWorkerMain');
const instances = run.starts.filter((s) => s.name === 'GradleWorkerMain');
console.log(`integrationTest: ${run.suites} suites, ${run.cases.length} test cases, wall ${run.wall.toFixed(0)} s, `
    + `${contexts.length} cached contexts, ${instances.length} programmatic instances`);
if (args['list-contexts']) {
    for (const s of [...run.starts].sort((a, b) => a.at - b.at)) {
        console.log(`    ${s.suite.replace('org.example.oms.', '').padEnd(60)} Started ${s.name} in ${s.seconds} seconds`);
    }
}

check(`cached test contexts <= ${limits.contexts} (AC-4)`, contexts.length <= limits.contexts, `${contexts.length}`);
check(`programmatic instances <= ${limits.instances} (AC-4)`, instances.length <= limits.instances, `${instances.length}`);
check(`integrationTest wall time <= ${limits.wall} s (AC-5)`, run.suites > 0 && run.wall <= limits.wall,
    `${run.wall.toFixed(0)} s`);

const failed = run.cases.filter((c) => c.failed);
check('no failed or errored test', failed.length === 0, failed.slice(0, 10).map((c) => c.key).join(', '));
const skipped = run.cases.filter((c) => c.skipped);
check('no skipped test', skipped.length === 0, skipped.slice(0, 10).map((c) => c.key).join(', '));

if (args.baseline) {
    const lines = fs.readFileSync(args.baseline, 'utf8').trim().split(/\r?\n/);
    const expected = new Map();
    for (const line of lines.slice(1)) {
        const [cls, test] = line.split('\t');
        const key = `${cls}#${test}`;
        expected.set(key, (expected.get(key) ?? 0) + 1);
    }
    const count = new Map();
    for (const c of run.cases) {
        count.set(c.key, (count.get(c.key) ?? 0) + 1);
    }
    const total = [...expected.values()].reduce((a, b) => a + b, 0);
    const missing = [...expected.keys()].filter((k) => (count.get(k) ?? 0) < expected.get(k));
    const duplicated = [...expected.keys()].filter((k) => (count.get(k) ?? 0) > expected.get(k));
    check(`every one of the ${total} baseline cases ran exactly as often as in the baseline (AC-6)`,
        missing.length === 0 && duplicated.length === 0,
        `missing ${missing.length}${missing.length ? ' (' + missing.slice(0, 10).join(', ') + ')' : ''}, `
        + `duplicated ${duplicated.length}${duplicated.length ? ' (' + duplicated.slice(0, 10).join(', ') + ')' : ''}`);
    const extra = [...count.keys()].filter((k) => !expected.has(k));
    console.log(`    cases not in the baseline (information): ${extra.length}`);
    for (const key of extra.slice(0, 30)) {
        console.log(`      ${key.replace('org.example.', '')}`);
    }
}

const retry = retryMechanisms();
check('no automatic retry of failed tests (AC-6)', retry.length === 0, retry.join(', '));

process.exit(checks.every(Boolean) ? 0 : 1);

function readResults(dir) {
    if (!fs.existsSync(dir)) {
        console.error(`No results in ${dir}: run integrationTest first.`);
        process.exit(2);
    }
    const cases = [];
    const starts = [];
    let start = Infinity;
    let end = -Infinity;
    let suites = 0;
    for (const file of fs.readdirSync(dir).filter((f) => f.startsWith('TEST-') && f.endsWith('.xml'))) {
        const xml = fs.readFileSync(path.join(dir, file), 'utf8');
        const suiteTag = xml.match(/<testsuite [^>]*>/)?.[0] ?? '';
        const suite = attr(suiteTag, 'name') ?? file;
        const timestamp = attr(suiteTag, 'timestamp');
        let t0 = 0;
        if (timestamp) {
            t0 = Date.parse(timestamp.endsWith('Z') ? timestamp : timestamp + 'Z') / 1000;
            start = Math.min(start, t0);
            end = Math.max(end, t0 + Number(attr(suiteTag, 'time') ?? 0));
        }
        suites++;
        for (const m of xml.matchAll(/<testcase ([^>]*?)(\/>|>([\s\S]*?)<\/testcase>)/g)) {
            const body = m[3] ?? '';
            cases.push({
                key: `${attr(m[1], 'classname')}#${attr(m[1], 'name')}`,
                failed: /<failure|<error/.test(body),
                skipped: /<skipped/.test(body),
            });
        }
        const out = xml.match(/<system-out><!\[CDATA\[([\s\S]*?)\]\]><\/system-out>/)?.[1] ?? '';
        let order = 0;
        for (const m of out.matchAll(/Started (\S+) in ([\d.]+) seconds/g)) {
            starts.push({ suite, name: m[1], seconds: Number(m[2]), at: t0 + (order++) / 1000 });
        }
    }
    return { cases, starts, suites, wall: suites ? end - start : 0 };
}

function retryMechanisms() {
    const found = [];
    const gradle = fs.readFileSync(path.join(core, 'build.gradle'), 'utf8');
    for (const [label, pattern] of [
        ['org.gradle.test-retry in build.gradle', /org\.gradle\.test-retry/],
        ['retry block in build.gradle', /\bretry\s*\{/],
        ['maxRetries in build.gradle', /maxRetries/],
        ['rerunFailingTestsCount in build.gradle', /rerunFailingTestsCount/],
    ]) {
        if (pattern.test(gradle)) found.push(label);
    }
    for (const file of walk(path.join(core, 'src', 'test'))) {
        const text = fs.readFileSync(file, 'utf8');
        if (/@RetryingTest\b/.test(text)) found.push(`@RetryingTest in ${path.relative(core, file)}`);
        if (/junit-pioneer|org\.junitpioneer/.test(text)) found.push(`junit-pioneer in ${path.relative(core, file)}`);
    }
    if (/junit-pioneer|org\.junitpioneer/.test(gradle)) found.push('junit-pioneer in build.gradle');
    return found;
}

function* walk(dir) {
    for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
        const full = path.join(dir, entry.name);
        if (entry.isDirectory()) yield* walk(full);
        else if (/\.(java|kts?|gradle|properties|ya?ml)$/.test(entry.name)) yield full;
    }
}

function attr(tag, name) {
    return tag.match(new RegExp(`\\b${name}="([^"]*)"`))?.[1];
}

function parseArgs(argv) {
    const out = {};
    for (let i = 0; i < argv.length; i++) {
        const a = argv[i];
        if (a === '--help' || a === '-h') out.help = true;
        else if (a === '--list-contexts') out['list-contexts'] = true;
        else if (a.startsWith('--')) out[a.slice(2)] = argv[++i];
    }
    return out;
}
