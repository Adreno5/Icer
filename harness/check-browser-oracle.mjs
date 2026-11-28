import path from 'node:path';
import assert from 'node:assert/strict';
import {groups,primary,root} from './cases.mjs';
import {decodeTape,stateDigest} from './replay.mjs';
import {originalPath,outputPath,save,readJson} from './report.mjs';
// Optional independent oracle. The ordinary suite does not need this archive.
const archive=path.join(root,'.controller-validation'),reference=readJson(originalPath);
const browser=readJson(path.join(archive,'speed-final-20261101.json'));
const out={htmlSha256:reference.htmlSha256,source:'speed-final-traces',cases:{},ticks:0,matchedSummaryMetrics:0};
for(const name of [...primary,...groups.legacy]){
  const m=reference.metrics[name],old=browser.metrics[name],samples=readJson(path.join(archive,'speed-final-traces',name+'.json'));
  const masks=decodeTape(m.replay.tape);assert.equal(samples.length,m.ticks);const digest=stateDigest(samples);
  assert.equal(digest,m.replay.trajectorySha256,`${name}: eight-field state history differs`);
  for(let i=0;i<samples.length;i++)assert.equal(samples[i].keys,['W','A','S','D'].filter((_,bit)=>masks[i]&(1<<bit)).join(''),`${name}: applied keys @${i+1}`);
  for(const [k,value,eps] of [['rmsCrossTrack',old.rmsCrossTrackError,1e-10],['maxCrossTrack',old.maxCrossTrackError,1e-10],['offIceTicks',old.offIceTicks,0],['centerGroundTicks',old.centerGroundTicks,0]]){
    assert(Math.abs(m[k]-value)<=eps,`${name}.${k} differs`);out.matchedSummaryMetrics++;
  }
  out.cases[name]={ticks:m.ticks,trajectorySha256:digest,allKeyMasksMatch:true};out.ticks+=m.ticks;
}
if(process.argv.length>2){assert(process.argv.length===4&&process.argv[2]==='--output','usage: node harness/check-browser-oracle.mjs [--output FILE]');save(outputPath(process.argv[3],[]),out);}
console.log(`MATCH: ${Object.keys(out.cases).length} courses, ${out.ticks} full physical states and WASD masks, ${out.matchedSummaryMetrics} metrics`);
