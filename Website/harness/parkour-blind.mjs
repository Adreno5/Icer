// Reproducible blind run. Keep failures in the report even if generation fails.
import {randomInt} from 'node:crypto';
import {writeFileSync} from 'node:fs';
import '../Icer3D/icer-parkour.js';
import '../Icer3D/icer-course.js';
import '../Icer3D/icer-driver.js';
import '../Icer3D/icer-experiments.js';

const {build,profiles,replay} = globalThis.IcerExperiments;
const args = process.argv.slice(2);
const start = Number(args[0] ?? randomInt(2**32));
const count = Number(args[1] ?? 10), legs = Number(args[2] ?? 9), depth = Number(args[3] ?? 2);
const kinds = (args[4] ?? 'drops,mixed,islands').split(',');
if (![start,count,legs,depth].every(Number.isSafeInteger) || start<0 || start>=2**32 ||
    count<1 || count>10000 || legs<1 || legs>12 || ![2,3].includes(depth) ||
    kinds.some(k=>!['drops','mixed','islands'].includes(k)))
  throw Error('Usage: node harness/parkour-blind.mjs [startSeed] [count] [legs] [2|3] [drops,mixed,islands] [report.json]');

const results = [];
console.log({start,count,legs,depth,kinds});
for (const kind of kinds) {
  const rows = [];
  for (let i=0;i<count;i++) {
    const opts = {kind,seed:(start+i)>>>0,legs,depth};
    const row = {...opts,generated:false,ok:false,profiles:[]};
    rows.push(row);
    const before = performance.now();
    try {
      // build() only returns the sorted terrain and aggregate counts.
      const {map,stats} = build(opts);
      row.generated = true;
      row.genMs = Math.round(performance.now()-before);
      row.hazards = stats.hazards;
      for (const config of profiles) {
        const t = performance.now();
        const result = IcerDriver.solve(structuredClone(map),config);
        row.profiles.push({...result.stats,ok:result.ok,ms:Math.round(performance.now()-t),reason:result.reason});
        if (!result.ok) continue;
        const frames = replay(map,result.keys);
        row.ticks = frames.length-1;
        row.ok = true;
        break;
      }
    } catch (e) {
      row.error = e.message;
    }
    if (!row.ok) console.error('FAIL',kind,row.seed,row.error??row.profiles.at(-1)?.reason);
  }
  const durations = rows.map(row=>row.profiles.reduce((t,r)=>t+r.ms,0)).sort((a,b)=>a-b);
  console.log({kind,generated:rows.filter(r=>r.generated).length,passed:rows.filter(r=>r.ok).length,
    failures:rows.filter(r=>!r.ok).map(r=>r.seed),medianMs:durations[Math.floor(.5*count)],
    p95Ms:durations[Math.ceil(.95*count)-1]});
  results.push(...rows);
  if (args[5]) writeFileSync(args[5],JSON.stringify(results,null,2)+'\n');
}
if (results.some(r=>!r.ok)) process.exitCode=1;
