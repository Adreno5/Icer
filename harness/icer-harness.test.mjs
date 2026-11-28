import test from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';
const runner = fileURLToPath(new URL('./icer-harness.mjs', import.meta.url));
const call = (...args) => spawnSync(process.execPath, [runner,'--html',referenceHtml,...args], { encoding: 'utf8' });
test('five named primary fixtures are selectable by group', () => {
  const result = call('--list');
  for (const name of ['algorithm_test_map','boundary_map','hairpin_map','lookahead_map','oscillation_map']) assert.match(result.stdout, new RegExp(name));
  assert.equal(result.status, 0);
});
test('an unknown selection must not produce an empty passing benchmark', () => {
  const result = call('--case','not-a-course');
  assert.notEqual(result.status, 0);
  assert.match(result.stderr, /unknown case/i);
});
test('inventory keeps the difficult U/S, both equivalent worlds, transforms and disturbed runs', () => {
  const result = call('--list');
  for (const n of ['wide_u_cut','narrow_s','narrow_u','tight_fast_entry','narrow_straight_packed', 'bend_blue_w8_tiles','bend_mirror','bend_translate','bend_kick_left','bend_kick_right']) assert.ok(result.stdout.includes(n),n);
});
test('a physical regression cannot pass on the gains of another metric', async () => {
  const { compareMetrics } = await import('./gates.mjs');
  const base={ticks:100,seconds:5,length:100,progressPerTick:1,rmsCrossTrack:0.5,maxCrossTrack:1,offIceTicks:0,fullyOffIceTicks:0,centerGroundTicks:0,offIceWithSafeRouteCenter:0};
  for(const change of [{ticks:101},{rmsCrossTrack:0.51},{maxCrossTrack:1.01},{offIceTicks:1},{progressPerTick:NaN}]) assert.ok(compareMetrics({...base,...change},base).failures.length>0,JSON.stringify(change));
  assert.equal(compareMetrics(base,base).failures.length,0);
});
import fs from 'node:fs';
import path from 'node:path';
import {fixture,root} from './cases.mjs';
import {runCourse} from './measure.mjs';
import {legacyGates,compareCase,comparePair,summary} from './gates.mjs';
import {pinnedBaseline,detail,outputPath,aggregateFailures} from './report.mjs';
import {replayCourse,hash,decodeTape} from './replay.mjs';
import {runIsolated} from './worker.mjs';
const original=pinnedBaseline();
const referenceHtml=path.join(root,'harness',original.snapshot);
const html=fs.readFileSync(referenceHtml,'utf8');
const patchApi=fn=>html+`\n<script>{const base=globalThis.iceBoatLab;globalThis.iceBoatLab=Object.freeze({...base,${fn}});}</script>`;
test('one nonfinite coordinate (even JSON-cloned to null) fails at the offending real tick',()=>{
  for(const value of ['NaN','null','Infinity'])assert.throws(()=>runCourse({html:patchApi(`autoTick(){return {...base.autoTick(),x:${value}}}`),name:'straight',maxTicks:2}),/tick 1\.x is not finite/);
});
test('a stuck physics clock or premature stop cannot be counted as arrival',()=>{
  assert.throws(()=>runCourse({html:patchApi('autoTick(){return base.getState()}'),name:'straight',maxTicks:2}),/did not advance/);
  const result=runCourse({html:patchApi('getView(){const v=base.getView();if(base.getState().tick===1)v.playing=false;return v}'),name:'straight'});
  assert.equal(result.ticks,1);assert.equal(result.finished,false);assert.equal(result.timedOut,false);
});
test('tick limit is a failing CLI outcome, with partial metrics and an explicit timeout',t=>{
  const tmp=fs.mkdtempSync(path.join(root,'harness','tmp','selftest-')),out=path.join(tmp,'result.json');
  t.after(()=>{if(fs.existsSync(out))fs.unlinkSync(out);fs.rmdirSync(tmp);});
  const r=call('--case','straight','--max-ticks','1','--output',out);assert.equal(r.status,1);const j=JSON.parse(fs.readFileSync(out));
  assert.equal(j.passed,false);assert.equal(j.metrics.straight.finished,false);assert.equal(j.metrics.straight.timedOut,true);assert.equal(j.metrics.straight.ticks,1);
  const replay=call('--case','straight','--replay',out);assert.equal(replay.status,1);assert.match(replay.stdout,/REPLAY straight: 1 ticks/);assert.match(replay.stderr,/recorded failure reproduced/);
});
test('a synchronous infinite loop in the HTML is stopped by a different thread',async()=>{
  await assert.rejects(runIsolated({html:'<script>for(;;){}</script>',name:'straight',maxTicks:2},200),/wall timeout/);
});
test('persisted disturbed replay consumes all five injected ticks without starting the controller',()=>{
  const record=original.metrics.bend_kick_left, source=patchApi('autoTick(){throw Error("autoplay must not run")}');
  assert.equal(record.replay.tape.injections.length,5);assert.equal(record.autoTicks+5,record.ticks);
  assert.equal(replayCourse({html:source,name:'bend_kick_left',record,maxTicks:6000}).verifiedTicks,record.ticks);
});
test('truncated, corrupt or physically different authenticated key tapes fail closed',()=>{
  const name='straight',fresh=()=>structuredClone(original.metrics[name]);let r=fresh();r.replay.tape.rows[0][1]^=1;
  assert.throws(()=>replayCourse({html,name,record:r,maxTicks:6000}),/checksum/);
  r.replay.tapeSha256=hash(r.replay.tape);assert.throws(()=>replayCourse({html,name,record:r,maxTicks:6000}),/trajectory mismatch/);
  r=fresh();r.replay.tape.rows[0][0]-=5;assert.throws(()=>decodeTape(r.replay.tape),/do not cover/);
});
test('wide U tests full-hull safety and centerline, never a historical inside-cut quota',()=>{
  const m={...original.metrics.wide_u_cut,apexZ:20,rmsCrossTrack:.4,maxCrossTrack:1};assert.deepEqual(legacyGates('wide_u_cut',m),[]);
  for(const change of [{rmsCrossTrack:.69},{maxCrossTrack:1.38},{offIceTicks:1}])assert(legacyGates('wide_u_cut',{...m,apexZ:15,...change}).length);
  assert(legacyGates('wide_u_cut',original.metrics.wide_u_cut).length);
});
test('long or zero S is not a gate; excessive entry speed or impossible impulses are',()=>{
  const m={...original.metrics.tight_fast_entry};for(const maxSRun of [0,30,100])assert.deepEqual(legacyGates('tight_fast_entry',{...m,maxSRun,bendEntrySpeed:1.4}),[]);
  for(const change of [{bendEntrySpeed:2.1},{approachPeak:.4},{appliedKeyTicks:1},{maxImpulseResidual:.001},{offIceTicks:1}])assert(legacyGates('tight_fast_entry',{...m,...change}).length);
});
test('terminal full-W equality passes; aggregate gains cannot hide a hull or RMS regression',()=>{
  const m=original.metrics.narrow_straight_blue;assert.equal(m.keyCounts.w,m.ticks);assert.deepEqual(compareCase(m,m).failures,[]);
  const a=summary(original.metrics,['narrow_straight_blue','hairpin_map']);assert.deepEqual(aggregateFailures(a,a),[]);
  for(const worse of [{offIceTicks:a.offIceTicks+1},{rmsCrossTrack:a.rmsCrossTrack+.01}])assert(aggregateFailures({...a,ticks:a.ticks-1,...worse},a).length);
});
test('pair gaps are checked and compare details label historical/zero baselines correctly',()=>{
  const name='bend_blue_w8_tiles',ref='bend_blue_w8',old=original.metrics,x={...old,[name]:{...old[name],ticks:old[name].ticks+1}};
  assert(comparePair(name,ref,x,old).failures.some(s=>s.includes('ticks')));
  const d=detail({maxSRun:25,offIceTicks:1},{maxSRun:2,offIceTicks:0});assert.equal(d.maxSRun.role,'historical only');assert.equal(d.offIceTicks.delta,1);assert.equal(d.offIceTicks.percent,null);
});
test('output cannot overwrite the primary baseline, fixtures, an input, or production',()=>{
  for(const p of ['harness/baselines/original.json','harness/data/raster.json','harness/tmp/original-a/map.json','index.html','boundary_map.json'])assert.throws(()=>outputPath(path.join(root,p),[]));
  const p=path.join(root,'harness','reports','selfcheck.json');assert.equal(outputPath(p,[]),p);assert.throws(()=>outputPath(p,[p]));
});
test('reflecting unit tiles maps x -> -x-1, not -x; the raster is fixed input',()=>{
  const ref=fixture('bend_blue_w8_tiles').map,mirror=fixture('bend_tiles_mirror_translate').map;
  assert.equal(ref.tiles.length,1143);assert.equal(mirror.tiles.length,ref.tiles.length);
  assert.deepEqual(mirror.tiles[0],{...ref.tiles[0],x:-79-ref.tiles[0].x-1,z:41+ref.tiles[0].z});
});
test('acceptance is not per-case Pareto: primary must improve twice; secondary elapsed time is diagnostic',async()=>{
  const {acceptance}=await import('./gates.mjs');const b=original.metrics.straight;
  const s={...b,ticks:b.ticks+1,seconds:b.seconds+.05,replay:{...b.replay,verifiedTicks:b.ticks+1},unsafeReport:0,chordClaimErrors:0,retreatClaimErrors:0,unsafeDisplay:0,displayClaimErrors:0};
  assert.equal(acceptance('straight',s,b).length,0);assert(compareCase(s,b).failures.length);
  const p=original.metrics.boundary_map;assert(acceptance('boundary_map',{...p,unsafeReport:0,chordClaimErrors:0,retreatClaimErrors:0,unsafeDisplay:0,displayClaimErrors:0},p).length>=2);
});
test('a proven unsafe previous target may retreat; a falsely safe chord must fail',async()=>{
  const {auditTarget,newAudit}=await import('./target.mjs');const lab={terrainAt:(x,z)=>z===0&&x===2?'ground':'blue'};
  const boat={x:0,z:.5,tick:4},p={x:0,z:3,s:3},old={x:4,z:.5,s:6},r={p,projection:{x:0,z:.5},targetChordSafe:true,safeRetreat:true,lastSafeRetreat:{tick:4,fromS:6,toS:3,reason:'previous-chord-unsafe',newChordSafe:true}};
  const a=newAudit();auditTarget(a,lab,boat,r,old);assert.equal(a.retreatsOldUnsafe,1);assert.equal(a.unsafeReport+a.chordClaimErrors+a.retreatClaimErrors,0);
  auditTarget(a,lab,boat,{...r,p:old,safeRetreat:false},null);assert.equal(a.unsafeReport,1);assert.equal(a.chordClaimErrors,1);
});

test('a safe displayed point can lag p; false-safe, off-arc and out-of-range frames fail',async()=>{
  const {newAudit,auditDisplay}=await import('./target.mjs');
  const lab={terrainAt:(x,z)=>x===2&&z===0?'ground':'blue',sampleRoute:s=>({x:0,z:s})},boat={x:0,z:0,tick:1};
  const route={length:10,p:{x:0,z:6,s:6},displayP:{x:0,z:2,s:2},projection:{x:0,z:0},displayChordSafe:true};
  const a=newAudit();auditDisplay(a,lab,boat,route);assert.equal(a.unsafeDisplay+a.displayClaimErrors,0);
  assert.throws(()=>auditDisplay(a,lab,boat,{...route,displayP:{x:0,z:7,s:7}}),/arc range/);
  assert.throws(()=>auditDisplay(a,lab,boat,{...route,displayP:{x:0,z:3,s:2}}),/off route/);
  const wet=newAudit();auditDisplay(wet,{terrainAt:()=>'ground'},boat,{...route,displayChordSafe:false});assert.equal(wet.displayUnsupportedOrigins,1);assert.equal(wet.unsafeDisplay,0);
  const bad=newAudit();auditDisplay(bad,{terrainAt:lab.terrainAt},boat,{...route,displayP:{x:4,z:0,s:2}});assert.equal(bad.unsafeDisplay,1);assert.equal(bad.displayClaimErrors,1);
});
test('only the two colocated representations require identical serialized WASD and entire state history',async()=>{
  const {exactPair}=await import('./gates.mjs');const m=original.metrics['straight_blue_w6'];
  for(const n of ['straight_blue_w6_tiles','bend_blue_w8_tiles']){
    assert.deepEqual(exactPair(n,m,m).failures,[]);
    const other=structuredClone(m);other.replay.tape.rows[0][1]^=1;assert(exactPair(n,m,other).failures.length);
    const changed=structuredClone(m);changed.replay.trajectorySha256='f'.repeat(64);assert(exactPair(n,m,changed).failures.length);
  }
  assert.equal(exactPair('bend_mirror',m,m),null);
});
test('transform history is diagnostic, but counts and real fixed-input mirror/translation physics still gate',async()=>{
  const {acceptance}=await import('./gates.mjs'),{proveGeometry}=await import('./geometry.mjs');
  for(const name of ['bend_translate','bend_mirror','bend_tiles_mirror_translate']){
    const b=original.metrics[name],m={...b,unsafeReport:0,chordClaimErrors:0,retreatClaimErrors:0,unsafeDisplay:0,displayClaimErrors:0,
      geometry:{...b.geometry,referenceTraceSha256:'a'.repeat(64),transformedTraceSha256:'b'.repeat(64)}};
    assert.deepEqual(acceptance(name,m,b),[]);
    assert(acceptance(name,{...m,geometry:{...m.geometry,iceCells:0}},b).length);
    assert.equal(proveGeometry(html,name).mixedContactTicks,b.geometry.mixedContactTicks);
  }
  // A small persistent translation force is not float error. Terrain and the input tape are unchanged.
  const bad=html+`<script>{const f=IceBoatPhysics26_2;globalThis.IceBoatPhysics26_2=Object.freeze({...f,step(s,k,t){const q=f.step(s,k,t);if(s.z < -40)q.vx+=.001;return q;}})}</script>`;
  assert.throws(()=>proveGeometry(bad,'bend_translate'),/translated real-edge vx/);
});
test('same-coordinate equality detects a different initial state, or an intermediate tick even when the last state matches',async()=>{
  const {exactPair}=await import('./gates.mjs'),{stateDigest}=await import('./replay.mjs');const m=original.metrics.straight_blue_w6;
  const altered=structuredClone(m);altered.replay.tape.start.vx+=.0001;altered.replay.tapeSha256=hash(altered.replay.tape);
  const sameKeys=exactPair('straight_blue_w6_tiles',m,altered);assert.equal(sameKeys.keysEqual,true);assert.equal(sameKeys.startEqual,false);assert(sameKeys.failures.length);
  const s=m.replay.tape.start,end={...s,tick:2};const a=structuredClone(m),b=structuredClone(m);
  a.replay.trajectorySha256=stateDigest([{...s,tick:1},end]);b.replay.trajectorySha256=stateDigest([{...s,tick:1,yaw:1e-12},end]);
  assert.deepEqual(exactPair('bend_blue_w8_tiles',a,b).failures,['exact tiles/stroke invariant: stateShaEqual']);
  const corrupt=structuredClone(m);corrupt.replay.tape.rows[0][0]=1;
  assert(exactPair('bend_blue_w8_tiles',m,corrupt).failures.length);
});
