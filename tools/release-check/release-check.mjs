// Says whether the version of the Gradle modules is fit for a release (SPEC-0199).
//
//   node tools/release-check/release-check.mjs [<repository root>]
//
// Every module of settings.gradle must have the same version, and a version without -SNAPSHOT must
// have an entry "## <version> — <YYYY-MM-DD>" in CHANGELOG.md.
// Exit codes: 0 fit, 1 not fit; the problems are on stderr.
import { existsSync, readFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const root = process.argv[2] ?? path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..', '..');
const read = (file) => readFileSync(path.join(root, file), 'utf8');

/** The module's own version: at the start of a line, unlike the versions of plugins and tools. */
const versionOf = (module) => read(`${module}/build.gradle`).match(/^version = '([^']+)'/m)?.[1];

/** The version that most modules have. */
function mostFrequent(versions) {
  const count = (v) => versions.filter((other) => other === v).length;
  return versions.reduce((best, v) => (count(v) > count(best) ? v : best));
}

function problemsOf(modules) {
  if (!modules.length) return ['settings.gradle includes no module'];
  const without = modules.filter((m) => !m.version);
  if (without.length) return without.map((m) => `${m.name}: build.gradle has no version`);

  const expected = mostFrequent(modules.map((m) => m.version));
  const problems = modules.filter((m) => m.version !== expected)
    .map((m) => `${m.name}: version ${m.version}, the other modules have ${expected}`);
  if (!expected.endsWith('-SNAPSHOT') && !hasEntry(expected)) problems.push(`CHANGELOG.md has no entry for ${expected}`);
  return problems;
}

function hasEntry(version) {
  if (!existsSync(path.join(root, 'CHANGELOG.md'))) return false;
  const heading = `## ${version} — `;
  return read('CHANGELOG.md').split(/\r?\n/)
    .some((line) => line.startsWith(heading) && /^\d{4}-\d\d-\d\d$/.test(line.slice(heading.length)));
}

const modules = [...read('settings.gradle').matchAll(/^includeBuild\('([^']+)'\)/gm)]
  .map(([, name]) => ({ name, version: versionOf(name) }));
const problems = problemsOf(modules);
if (problems.length) {
  console.error(problems.join('\n'));
  process.exitCode = 1;
} else {
  console.log(`${modules.length} modules at ${modules[0].version}`);
}
