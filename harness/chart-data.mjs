// Build figure data from the sealed web report; refuse a different map, tape or trajectory.
// stdout is consumed by plot-comparison.py. No production files or reports are changed.
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import {createHash} from 'node:crypto';
import {fixture, names, primary, root} from './cases.mjs';
import {loadLab} from './lab.mjs';
import {pinnedBaseline} from './report.mjs';
import {decodeTape, hash, keys, stateDigest} from './replay.mjs';

const file = rel => fs.readFileSync(path.join(root,rel));
const sha = data => createHash('sha256').update(data).digest('hex');
const baseline = pinnedBaseline();
const bundle = JSON.parse(file('harness/reports/final/summary.json'));
const labPage = bundle.pages.find(page=>page.id==='lab');
const reportBytes = file('harness/reports/final/'+labPage.artifact);
assert.equal(sha(reportBytes),labPage.artifactSha256,'final lab report does not match manifest');
const report = JSON.parse(reportBytes), html = file(labPage.html);
assert.equal(sha(html), report.htmlSha256,'this is not the measured page');
assert.equal(report.baselineHtmlSha256,baseline.htmlSha256);
assert.equal(report.aggregates.primary.completeFive,true);
const fields = ['ticks','seconds','length','progressPerTick','rmsCrossTrack','maxCrossTrack','offIceTicks'];
const rows = names.map(name=>{
  const records = [baseline.metrics[name], report.metrics[name]];
  assert.equal(records[0].fixtureSha256, records[1].fixtureSha256);
  assert.deepEqual(records[0].replay.tape.start,records[1].replay.tape.start,`${name}: start states differ`);
  for(const r of records){assert(r.finished && !r.timedOut); for(const k of fields)assert(Number.isFinite(r[k]));}
  return {name,primary:primary.includes(name), values:records.map(r=>Object.fromEntries(fields.map(k=>[k,r[k]])))};
});

// This illustration has one bend between tangent straights. Detect its stations from the
// cubic handles, not the boat's error, so both versions use exactly the same plotted window.
const name='wide_u_cut', {map}=fixture(name), {lab,physics}=loadLab(html.toString('utf8'));
lab.importData(map);
const turning = map.routes.filter(({points:p})=>{
  const dx=p[3].x-p[0].x, dz=p[3].z-p[0].z;
  return p.slice(1,-1).some(q=>dx*(q.z-p[0].z)!==dz*(q.x-p[0].x));
});
assert(turning.length>0);
const station = p=>lab.projectRoute(p.x,p.z).s;
const bend = [station(turning[0].points[0]), station(turning.at(-1).points[3])];
const {length} = report.metrics[name];
const samples = Math.ceil(length/physics.HALF_WIDTH)*4;
const route = Array.from({length:samples+1}, (_,i)=>{
  const p=lab.sampleRoute(length*i/samples); return [p.x,p.z,p.s];
});
const curve=route.filter(p=>p[2]>=bend[0] && p[2]<=bend[1]);
const pad=Math.ceil(Math.max(...map.curves.map(c=>c.width))/2)+1;
const xs=curve.map(p=>p[0]), zs=curve.map(p=>p[1]);
for(const c of turning)for(const p of [c.points[0],c.points[3]]){xs.push(p.x);zs.push(p.z);}
const xmin=Math.floor(Math.min(...xs))-pad,xmax=Math.ceil(Math.max(...xs))+pad;
const zmin=Math.floor(Math.min(...zs))-2*pad,zmax=Math.ceil(Math.max(...zs))+pad;
const ice=Array.from({length:zmax-zmin},(_,j)=>Array.from({length:xmax-xmin},(_,i)=>lab.terrainAt(xmin+i,zmin+j)!=='ground'?1:0));
function trace(r){
  assert.equal(r.fixtureSha256,hash(map)); const {tape,tapeSha256,trajectorySha256}=r.replay;
  assert.equal(hash(tape),tapeSha256); assert.equal(tape.ticks,r.ticks);
  let state=tape.start; const states=[];
  const coords=s=>{ const p=lab.projectRoute(s.x,s.z);return [s.x,s.z,p.s,(s.x-p.x)*(-p.tz)+(s.z-p.z)*p.tx,p.x,p.z]; };
  const points=[coords(state)];
  for(const mask of decodeTape(tape)){
    state=physics.step(state,keys(mask),lab.terrainAt); states.push(state); points.push(coords(state));
  }
  assert.equal(stateDigest(states),trajectorySha256,'open-loop replay diverged');
  const errors=points.slice(1).map(p=>p[3]);
  assert(Math.abs(Math.hypot(...errors)/Math.sqrt(r.ticks)-r.rmsCrossTrack)<1e-8,'lateral RMS differs');
  assert(Math.abs(Math.max(...errors.map(Math.abs))-r.maxCrossTrack)<1e-8,'peak deviation differs');
  return points;
}
const traces=[baseline.metrics[name],report.metrics[name]].map(trace);
process.stdout.write(JSON.stringify({tickRate:report.tickRate, rows, aggregate:report.aggregates.primary,
  example:{name,route,bend,ice,extent:[xmin,xmax,zmin,zmax],traces}}));
