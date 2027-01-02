// Takes the broker away until its standard input ends, then starts it again (SPEC-0202). A process of its
// own, because the input also ends when the suite fails, is interrupted or is killed.
// Arguments: the marker file, which the suite has written and this process deletes when the broker is back, and the options of `docker compose`.
import { spawn } from 'node:child_process';
import { rmSync, writeFileSync } from 'node:fs';

const [marker, ...compose] = process.argv.slice(2);
// The suite may be gone when something is written.
process.stdout.on('error', () => {});

const docker = (...args) =>
  new Promise((done) => {
    const child = spawn('docker', ['compose', ...compose, ...args], { stdio: ['ignore', 'ignore', 'pipe'] });
    let problem = '';
    child.stderr.on('data', (d) => (problem += d));
    child.on('error', (e) => done(e.message));
    child.on('close', (code) => done(code === 0 ? null : problem.trim() || `exit code ${code}`));
  });

const ended = new Promise((done) => process.stdin.resume().on('end', done).on('error', done));

const problem = await docker('stop', '-t', '10', 'broker');
console.log(problem ? `failed ${problem.replaceAll(/\s+/g, ' ')}` : 'down');
await ended; // never before the stop is done, or that would win
let failure = await docker('start', 'broker');
for (let attempt = 1; failure && attempt < 3; attempt++) {
  await new Promise((r) => setTimeout(r, 1_000));
  failure = await docker('start', 'broker');
}
// Nobody may be left to hear it, so the reason stays in the marker file for the next `verify:stack`.
if (failure) writeFileSync(marker, failure);
else rmSync(marker, { force: true });
