#!/usr/bin/env node
// SPEC-0109: checks oms-core's JaCoCo coverage report after `./gradlew check`.
//
//   node oms-core/scripts/coverage-report-check.mjs [--report-dir <dir>]
//
// Checks, each printed as PASS or FAIL (exit 0 only when all pass):
//   - build/reports/jacoco/test/jacocoTestReport.xml and build/reports/jacoco/test/html/index.html
//     exist (AC-6);
//   - in the XML, the class-level LINE counter of org/example/oms/service/OrderSpecifications has
//     covered > 0. Only an integration test exercises that class (its Specifications run against
//     Postgres), so this proves integrationTest's execution data is in the report.
// The module's line totals are printed for information. Coverage is reported, never compared to a
// threshold: there is no coverage gate (SPEC-0109 out of scope).

import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const INTEGRATION_ONLY_CLASS = 'org/example/oms/service/OrderSpecifications';

const args = process.argv.slice(2);
if (args.includes('--help')) {
    console.log(fs.readFileSync(fileURLToPath(import.meta.url), 'utf8')
        .split('\n').filter((l) => l.startsWith('//')).map((l) => l.slice(3)).join('\n'));
    process.exit(0);
}
const here = path.dirname(fileURLToPath(import.meta.url));
const dirArg = args.indexOf('--report-dir');
const reportDir = dirArg >= 0 ? args[dirArg + 1] : path.join(here, '..', 'build', 'reports', 'jacoco', 'test');
const xmlPath = path.join(reportDir, 'jacocoTestReport.xml');
const htmlPath = path.join(reportDir, 'html', 'index.html');

let ok = true;
function result(pass, text) {
    console.log(`${pass ? 'PASS' : 'FAIL'}  ${text}`);
    ok = ok && pass;
}

result(fs.existsSync(xmlPath), `XML report exists: ${xmlPath}`);
result(fs.existsSync(htmlPath), `HTML report exists: ${htmlPath}`);

if (fs.existsSync(xmlPath)) {
    const xml = fs.readFileSync(xmlPath, 'utf8');
    const classMatch = xml.match(new RegExp(`<class name="${INTEGRATION_ONLY_CLASS}"[^>]*>([\\s\\S]*?)</class>`));
    if (!classMatch) {
        result(false, `${INTEGRATION_ONLY_CLASS} is in the XML report`);
    } else {
        // Class-level counters are the class element's own children, after its <method> elements.
        const own = classMatch[1].replace(/<method\b[\s\S]*?<\/method>/g, '');
        const line = lineCounter(own);
        result(line !== null && line.covered > 0,
            `${INTEGRATION_ONLY_CLASS} (integration-only) covered lines > 0: `
            + (line ? `${line.covered} covered, ${line.missed} missed` : 'no LINE counter'));
    }
    // The report's own counters are the last ones in the file, after the last </package>.
    const totals = lineCounter(xml.slice(xml.lastIndexOf('</package>')));
    if (totals) {
        const all = totals.covered + totals.missed;
        console.log(`INFO  oms-core line coverage: ${totals.covered}/${all} `
            + `(${(100 * totals.covered / Math.max(all, 1)).toFixed(1)} %), reported only, no threshold`);
    }
}

process.exit(ok ? 0 : 1);

function lineCounter(text) {
    const m = text.match(/<counter type="LINE" missed="(\d+)" covered="(\d+)"\s*\/>/);
    return m ? { missed: Number(m[1]), covered: Number(m[2]) } : null;
}
