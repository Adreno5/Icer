import {isDeepStrictEqual} from 'node:util';
import {decodeTape,hash} from './replay.mjs';
import {primary} from './cases.mjs';
// Units are blocks, ticks and seconds at the simulator's 20 Hz. Integer
// budgets have no slack. Float tolerance is arithmetic noise, not a budget.
const directions={ticks:-1,seconds:-1,length:0,progressPerTick:1,rmsCrossTrack:-1,maxCrossTrack:-1,
  offIceTicks:-1,fullyOffIceTicks:-1,centerGroundTicks:-1,offIceWithSafeRouteCenter:-1};
const counts=new Set(['ticks','offIceTicks','fullyOffIceTicks','centerGroundTicks','offIceWithSafeRouteCenter']);
export function compareMetrics(actual,base) {
  const failures=[],delta={};
  for(const [key,direction] of Object.entries(directions)){
    const a=actual?.[key],b=base?.[key];
    if(!Number.isFinite(a)||!Number.isFinite(b)){failures.push(`${key}: missing or nonfinite candidate/baseline`);continue;}
    delta[key]=a-b; const eps=counts.has(key)?0:1e-9*Math.max(1,Math.abs(b));
    if((direction===0?Math.abs(a-b):-(a-b)*direction)>eps)failures.push(`${key}: ${b} -> ${a}`);
  }
  return {delta,failures};
}
// Physical assertions from controller_regression.py / controller_metrics.py.
// The browser-only display-target animation has no meaning in a data runner.
export function legacyGates(name,m) {
  const failures=[],check=(ok,msg)=>{if(!ok)failures.push(msg);};
  check(m.finished && !m.timedOut,'did not finish before both tick limits');
  // A shorter lookahead is not an unsafe chord. Geometric claims are audited separately.
  if(name==='straight')check(m.peakSpeed>1.75,'straight peak speed <= 1.75');
  if(name==='quarter')check(m.turningW>=3 && m.turningSideImpulse>.03,'quarter turn missing lateral W impulse');
  if(name==='long_straight')check(m.peakSpeed>3.4 && m.keyCounts.w>=m.ticks-2,'long straight throttled');
  if(name==='fast_entry')check(m.peakSpeed>2.5 && m.maxCrossTrack<=.5 && !m.centerGroundTicks,'fast entry: acceleration, half-block peak tracking or center-ground');
  if(['fast_entry','tight_fast_entry'].includes(name)){
    check(Number.isFinite(m.bendEntrySpeed) && m.bendEntrySpeed<m.approachPeak,`no measured braking before turn-in (${m.approachPeak} -> ${m.bendEntrySpeed})`);
    check(m.appliedKeyTicks===m.ticks && m.replay?.verifiedTicks===m.ticks && m.maxImpulseResidual<=1e-10 && !m.offIceTicks,'braking: applied WASD dynamics or whole-hull safety failed');
  }
  if(name==='tight_fast_entry')check(m.maxDistance<3.1 && !m.centerGroundTicks,'tight fast-entry overshoot/ground');
  if(name==='s_bend')check(m.maxDistance<1.5 && !m.offIceTicks && !m.legacyLowFrictionTicks,'S bend left broad ice or exceeded distance');
  if(['narrow_quarter','narrow_s','narrow_u'].includes(name))check(m.maxDistance<.7 && !m.centerGroundTicks,'narrow corner distance/ground');
  if(name==='wide_u_cut')check(m.maxCrossTrack<=1.375 && m.rmsCrossTrack<=.6875 && !m.offIceTicks && !m.centerGroundTicks,`wide U centerline: peak ${m.maxCrossTrack} <= 1.375, RMS ${m.rmsCrossTrack} <= 0.6875, hull-off ${m.offIceTicks}`);
  if(name.startsWith('narrow_straight_'))check(!m.offIceTicks && m.keyCounts.w/m.ticks>.98 && !m.keyCounts.s && m.peakSpeed>(name.endsWith('blue')?3.4:1.85),'narrow straight acceleration/safety');
  if(name==='bend_mixed')check(['blue','packed','ice'].every(k=>m.centers[k]>0) && m.maxFriction-m.minFriction>.008,'did not physically cross both retention values and all material bands');
  return failures;
}

export function compareCase(m,b,name){
  const result=compareMetrics(m,b);result.failures.push(...integrity(m,b,name));
  for(const k of ['rmsDistance','maxDistance','partialOffIceTicks','offIceWithDryRouteCenter','steeringSignSwitches','totalYawDegrees','unsafeReport','chordClaimErrors','retreatClaimErrors']){
    const av=m[k],bv=b?.[k];if(!Number.isFinite(av)||!Number.isFinite(bv)){result.failures.push(`${k}: missing/nonfinite Pareto metric`);continue;}
    result.delta[k]=av-bv;const eps=['rmsDistance','maxDistance','totalYawDegrees'].includes(k)?1e-9*Math.max(1,Math.abs(bv)):0;
    if(av-bv>eps)result.failures.push(`${k}: ${bv} -> ${av}`);
  }
  return result;
}
function integrity(m,b,name){
  const fail=[];
  if(!b?.finished || b.timedOut)fail.push('baseline absent or did not finish');
  if(!b?.fixtureSha256 || m.fixtureSha256!==b.fixtureSha256)fail.push('fixture fingerprint differs from baseline');
  if(!m.replay?.deterministicRepeat || m.replay.verifiedTicks!==m.ticks)fail.push('incomplete repeat/replay');
  if(m.injectedTicks!==b?.injectedTicks || JSON.stringify(m.replay?.tape?.injections)!==JSON.stringify(b?.replay?.tape?.injections))fail.push('disturbance schedule changed');
  if(m.geometry || b?.geometry){
    for(const f of ['reference','cells','iceCells','routeAndProjectionSamples','openLoopTicks','uniformIceTicks','mixedContactTicks']){
      if(m.geometry?.[f]===undefined || m.geometry[f]!==b?.geometry?.[f])fail.push(`fixed-input geometry/physics regression: ${f}`);
    }
    for(const f of ['referenceTraceSha256','transformedTraceSha256']){
      // A fixed-input colocated raster also pins the original vanilla step. A
      // transformed world proves its own contact/float envelopes in proveGeometry.
      if(!/^[0-9a-f]{64}$/.test(m.geometry?.[f]??'') || (Object.values(exactTwins).includes(name) && m.geometry[f]!==b?.geometry?.[f]))fail.push(`invalid fixed-input geometry trace: ${f}`);
    }
  }
  return fail;
}
export function pairGaps(a,b){
  const gaps={};for(const k of ['ticks','progressPerTick','rmsCrossTrack','maxCrossTrack','offIceTicks','fullyOffIceTicks'])gaps[k]=Math.abs(a[k]-b[k]);return gaps;
}
export function comparePair(name,reference,metrics,baseline){
  const a=metrics[name],b=metrics[reference],c=baseline[name],d=baseline[reference];
  if(![a,b,c,d].every(m=>m?.finished))return {reference,failures:['pair member missing or unfinished']};
  const actual=pairGaps(a,b),original=pairGaps(c,d),failures=[];
  for(const k of Object.keys(actual)){
    const eps=counts.has(k)?0:1e-9*Math.max(1,original[k]);
    if(!Number.isFinite(actual[k])||!Number.isFinite(original[k])||actual[k]>original[k]+eps)failures.push(`pair gap ${k}: ${original[k]} -> ${actual[k]}`);
  }
  return {reference,actual,original,failures};
}
export function summary(metrics,names){
  const rows=names.map(n=>metrics[n]).filter(m=>Number.isFinite(m?.ticks));
  if(!rows.length)return {cases:names.length,measured:0,finished:0};
  const sum=f=>rows.reduce((s,r)=>s+f(r),0),ticks=sum(r=>r.ticks),keyCounts={};
  for(const k of ['w','a','s','d'])keyCounts[k]=sum(r=>r.keyCounts[k]);const total=Object.values(keyCounts).reduce((a,b)=>a+b,0);
  return {cases:names.length,measured:rows.length,finished:sum(r=>Number(r.finished)),ticks,seconds:ticks/20,
    progressPerTick:sum(r=>r.progressPerTick*r.ticks)/ticks,rmsCrossTrack:Math.sqrt(sum(r=>r.rmsCrossTrack**2*r.ticks)/ticks),
    maxCrossTrack:Math.max(...rows.map(r=>r.maxCrossTrack)),offIceTicks:sum(r=>r.offIceTicks),fullyOffIceTicks:sum(r=>r.fullyOffIceTicks),
    keyCounts,wShare:total?keyCounts.w/total:0,sShare:total?keyCounts.s/total:0};
}

// The acceptance decision is separate from every observational/Pareto delta.
export function acceptance(name,m,b){
  const failures=[...integrity(m,b,name),...legacyGates(name,m)];
  if(!b)return failures;
  if(!Number.isFinite(m.length)||Math.abs(m.length-b.length)>1e-9*Math.max(1,b.length))failures.push('route length changed');
  for(const k of ['offIceTicks','fullyOffIceTicks','centerGroundTicks','offIceWithSafeRouteCenter']){
    if(!Number.isSafeInteger(m[k]) || m[k]>b[k])failures.push(`${k}: ${b[k]} -> ${m[k]}`);
  }
  for(const k of ['unsafeReport','chordClaimErrors','retreatClaimErrors','unsafeDisplay','displayClaimErrors'])if(m[k]!==0)failures.push(`${k}: ${m[k]}`);
  if(primary.includes(name)){
    if(!(m.ticks<b.ticks))failures.push(`primary not faster: ${b.ticks} -> ${m.ticks} ticks`);
    if(!(m.rmsCrossTrack<b.rmsCrossTrack-1e-9))failures.push(`primary RMS not reduced: ${b.rmsCrossTrack} -> ${m.rmsCrossTrack}`);
  }
  return failures;
}

export const exactTwins={straight_blue_w6:'straight_blue_w6_tiles',bend_blue_w8:'bend_blue_w8_tiles'};
// The digest covers the eight fields of *every* successive tick, not just arrival.
export function compareRecordings(a,b,label='recording identity'){
  const failures=[],out={ticksEqual:false,startEqual:false,tapeEqual:false,keysEqual:false,stateShaEqual:false,firstDifferentKeyTick:null,failures};
  const ra=a?.replay,rb=b?.replay;
  if(!a?.finished || !b?.finished || a.timedOut || b.timedOut || !ra?.tape || !rb?.tape){failures.push(`${label}: missing completed pair recording`);return out;}
  out.ticksEqual=Number.isSafeInteger(a.ticks) && a.ticks>0 && a.ticks===b.ticks && [ra,rb].every(r=>r.verifiedTicks===a.ticks && r.tape.ticks===a.ticks);
  out.startEqual=isDeepStrictEqual(ra.tape.start,rb.tape.start);
  out.tapeEqual=isDeepStrictEqual(ra.tape,rb.tape) && hash(ra.tape)===ra.tapeSha256 && hash(rb.tape)===rb.tapeSha256 && ra.tapeSha256===rb.tapeSha256;
  try {
    const x=decodeTape(ra.tape),y=decodeTape(rb.tape);out.keysEqual=isDeepStrictEqual(x,y);
    if(!out.keysEqual){const i=x.findIndex((v,i)=>v!==y[i]);out.firstDifferentKeyTick=(i<0?x.length:i)+1;}
  }catch(e){failures.push(`${label}: invalid tape: ${e.message}`);}
  out.stateShaEqual=/^[0-9a-f]{64}$/.test(ra.trajectorySha256??'') && ra.trajectorySha256===rb.trajectorySha256;
  for(const k of ['ticksEqual','startEqual','tapeEqual','keysEqual','stateShaEqual'])if(!out[k])failures.push(`${label}: ${k}`);
  return out;
}
export function exactPair(variant,a,b){
  if(!Object.values(exactTwins).includes(variant))return null;
  return {policy:'exact same-coordinate raster',...compareRecordings(a,b,'exact tiles/stroke invariant')};
}
