#!/usr/bin/env node
// What the serializations of the order cost a fill (SPEC-0144 AC-7, finding R-21), read from a flight
// recording of oms-core.
import { spawn } from 'node:child_process';
import { createInterface } from 'node:readline';
import { pathToFileURL } from 'node:url';

const USAGE = `Usage: node scripts/write-cost-profile.mjs <recording.jfr> --fills <n> --fill-ms <ms> [--period-ms 10]

  --fills      the fills this instance applied while recording:
               increase(oms_execution_processor_process_count{instance="…",error="none"}[…])
  --fill-ms    the mean time of a fill: rate(oms_execution_processor_process_sum[…]) / rate(…_count[…])
  --period-ms  the sampling period of the recording (settings=profile: 10 ms)

Record with
  OMS_CORE_JAVA_TOOL_OPTIONS='-XX:StartFlightRecording=settings=profile,dumponexit=true,filename=/tmp/oms-core.jfr -XX:FlightRecorderOptions=stackdepth=256'
The stack depth matters: the dispatcher is up to 90 frames above a serialization, and the default of 64
cuts it off. Needs the JDK's jfr on the PATH.`;

const DISPATCH = 'command.CommandDispatcher.dispatch(';
/** Creates, acks and the other commands serialize orders too; only fills count. */
const FILL = 'execution.ExecutionCommandProcessor.process(';

/** Counts the samples of `jfr print` output, line by line: a recording of minutes has gigabytes of text. */
export async function countSamples(lines) {
  const counts = { samples: 0, fill: 0, remember: 0, toJson: 0, encode: 0 };
  let seen = null;
  for await (const line of lines) {
    if (line.startsWith('jdk.ExecutionSample')) seen = {};
    else if (seen && line.startsWith('}')) {
      counts.samples++;
      if (seen.dispatch && seen.fill) {
        counts.fill++;
        // remember() calls toJson(): each sample counts once.
        if (seen.remember) counts.remember++;
        else if (seen.toJson) counts.toJson++;
        else if (seen.encode) counts.encode++;
      }
      seen = null;
    } else if (seen) {
      seen.dispatch ||= line.includes(DISPATCH);
      seen.fill ||= line.includes(FILL);
      seen.remember ||= line.includes('LoadedOrders.remember(');
      seen.toJson ||= line.includes('LoadedOrders.toJson(');
      seen.encode ||= line.includes('OrderSnapshotCodec.encode(');
    }
  }
  return counts;
}

export function costs(c, { periodMs, fills, fillMs }) {
  const row = (name, samples) => ({ name, samples, msPerFill: (samples * periodMs) / fills, share: (samples * periodMs) / fills / fillMs });
  return [
    row('LoadedOrders.remember', c.remember),
    row('LoadedOrders.toJson (outside remember)', c.toJson),
    row('OrderSnapshotCodec.encode', c.encode),
    row('all serializations', c.remember + c.toJson + c.encode),
  ];
}

async function main(argv) {
  if (argv.includes('--help')) return console.log(USAGE), 0;
  const opts = { '--period-ms': '10' };
  let file;
  for (let i = 0; i < argv.length; i++) {
    if (argv[i].startsWith('--')) opts[argv[i]] = argv[++i];
    else file = argv[i];
  }
  const [fills, fillMs, periodMs] = ['--fills', '--fill-ms', '--period-ms'].map((k) => Number(opts[k]));
  if (!file || ![fills, fillMs, periodMs].every((n) => n > 0)) return console.error(USAGE), 2;

  const jfr = spawn('jfr', ['print', '--events', 'jdk.ExecutionSample', '--stack-depth', '256', file], { stdio: ['ignore', 'pipe', 'inherit'] });
  const exited = new Promise((resolve, reject) => jfr.on('error', reject).on('close', resolve));
  exited.catch(() => {}); // awaited below; a missing jfr also ends the output
  const counts = await countSamples(createInterface({ input: jfr.stdout }));
  const code = await exited;
  if (code !== 0) return console.error(`jfr exited with ${code}`), 1;

  console.log(`${file}: ${counts.samples} samples every ${periodMs} ms, ${counts.fill} of them in a fill; ${fills} fills of ${fillMs} ms\n`);
  console.log('| Serialization | Samples | ms per fill | Share of a fill |\n|---|---|---|---|');
  for (const r of costs(counts, { periodMs, fills, fillMs })) console.log(`| ${r.name} | ${r.samples} | ${r.msPerFill.toFixed(3)} | ${(r.share * 100).toFixed(1)}% |`);
  return 0;
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) process.exitCode = await main(process.argv.slice(2));
