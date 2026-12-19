// Export only the public map. The optional JVM benchmark keeps the goal in the referee.
import {mkdirSync, writeFileSync} from 'node:fs';
import {join} from 'node:path';
import {randomInt} from 'node:crypto';
import '../Icer3D/icer-parkour.js';
import '../Icer3D/icer-course.js';
import '../Icer3D/icer-driver.js';
import '../Icer3D/icer-experiments.js';

const [out,seed = randomInt(2**32),count = 10,legs = 9,depth = 2,kinds = 'drops,mixed,islands'] = process.argv.slice(2);
if (!out || ![seed,count,legs,depth].map(Number).every(Number.isSafeInteger) || seed<0 || seed>=2**32 ||
    count<1 || count>10000 || legs<1 || legs>12 || ![2,3].includes(+depth) ||
    kinds.split(',').some(k=>!['drops','mixed','islands'].includes(k)))
  throw Error('Usage: node harness/parkour-export.mjs folder [startSeed] [count] [legs] [2|3] [drops,mixed,islands]');
mkdirSync(out,{recursive:true});
let total=0;
for (const kind of kinds.split(',')) for (let i=0;i<count;i++) {
  const current=(+seed+i)>>>0;
  const {map} = IcerExperiments.build({seed:current,kind,legs:+legs,depth:+depth});
  writeFileSync(join(out,[kind,current,legs,depth].join('-')+'.json'),JSON.stringify(map)+'\n');
  total++;
}
console.log({seed,total,out});
