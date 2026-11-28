import assert from 'node:assert/strict';
import {newAudit,auditTarget,auditDisplay} from './target.mjs';
import {loadLab} from './lab.mjs';
import {fixture,oldRegression} from './cases.mjs';
import {footprint,materialAt,proveGeometry} from './geometry.mjs';
import {fields,numeric,near,hash,keys,letters,recordTape,verifyTape,stateDigest} from './replay.mjs';
const pointFields=['x','z','tx','tz','s','curvature'];
function checkDebug(debug,where) {
  // The app JSON-clones its view: NaN and Infinity may already look like null.
  for(const [k,v] of Object.entries(debug)){
    if(typeof v==='object' && v!==null)checkDebug(v,`${where}.${k}`);
    else if(v==null || typeof v==='number')assert(Number.isFinite(v),`${where}.${k} is not finite: ${v}`);
  }
}
function checkView(view,where){
  assert.equal(typeof view.playing,'boolean');assert.equal(view.inputMode,'auto');
  assert.equal(view.subtickPhase,0);numeric(view,['clock'],where);
  const r=view.route;numeric(r,['progress','length','ticks','targetProgress','maxError','demand'],where);
  numeric(r.projection,[...pointFields,'distance'],`${where}.projection`);numeric(r.p,pointFields,`${where}.target`);
  for(const p of [r.projection,r.p])near(Math.hypot(p.tx,p.tz),1,1e-7,`${where}.unit tangent`);
  near(r.progress,r.projection.s,1e-7,`${where}.measured progress`);checkDebug(r.debug,`${where}.debug`);
}
function drive(html,name,maxTicks,extraReads=false) {
  const {map,injections}=fixture(name),forced=new Map(injections);
  const {lab,physics,start}=loadLab(html);lab.importData(map);start();
  let view=lab.getView();checkView(view,'initial view');const initial=lab.getState();numeric(initial,fields,'initial boat');
  assert(view.playing && initial.tick===0,'auto did not start at tick zero');assert.equal(physics.HALF_WIDTH,1.375/2);
  const length=view.route.length,startS=view.route.progress,end=lab.sampleRoute(length);
  assert(length>0);numeric(end,pointFields,'finish');near(startS,0,.01,'spawn progress');
  for(const k of ['x','z']){near(initial[k],map.routes[0].points[0][k],1e-7,`spawn.${k}`);near(end[k],map.routes.at(-1).points[3][k],1e-7,`finish.${k}`);}
  const productionLimit=Math.max(250,Math.ceil(length/.2)*8),tickBudget=Math.min(maxTicks,oldRegression.includes(name)?700:6000);
  const entryS=name==='tight_fast_entry'?200:500;let priorPhysicalS=startS,approachPeak=0;
  const states=[],applied=[],turnImpulses=[];let prev=initial,autoTicks=0,lastTarget=view.route.p.s;
  let sumSq=0,maxCrossTrack=0,sumDistSq=0,maxDistance=0,peakSpeed=0,travelled=0,totalYawDegrees=0;
  let offIceTicks=0,fullyOffIceTicks=0,offIceWithSafeRouteCenter=0,offIceWithDryRouteCenter=0,firstOffIce=null;
  let minFriction=Infinity,maxFriction=-Infinity,legacyLowFrictionTicks=0,targetRegressions=0,bendEntrySpeed=null,apex=null;
  const centers={blue:0,ice:0,packed:0,ground:0};
  const audit=newAudit();auditTarget(audit,lab,initial,view.route,null);auditDisplay(audit,lab,initial,view.route);let oldDisplay=view.route.p;
  while(view.playing && states.length<tickBudget && autoTicks<productionLimit){
    const before=view.route,tick=states.length+1,mask=forced.get(tick);
    if(extraReads){lab.getView();lab.getView();} // observer cadence may not change WASD or the next state
    const state=mask===undefined?lab.autoTick():lab.step(keys(mask));
    if(mask===undefined)autoTicks++;else applied.push([tick,mask]);
    numeric(state,fields,`tick ${tick}`);assert.equal(state.tick,tick,'physics clock did not advance exactly once');
    near(state.x-prev.x,state.vx,1e-9,'integrated vx');near(state.z-prev.z,state.vz,1e-9,'integrated vz');
    assert(state.friction>0 && state.friction<=1,`invalid friction @${tick}`);
    view=lab.getView();checkView(view,`view@${tick}`);assert.equal(view.clock,tick);assert.equal(view.route.ticks,autoTicks);assert.equal(view.route.length,length);
    const r=view.route,p=lab.projectRoute(state.x,state.z);numeric(p,[...pointFields,'distance'],'physical projection');
    near(Math.hypot(p.tx,p.tz),1,1e-7,'physical projection unit tangent');
    const speed=Math.hypot(state.vx,state.vz),side=(state.x-p.x)*(-p.tz)+(state.z-p.z)*p.tx;
    assert(Number.isFinite(side)&&p.distance>=0);near(p.distance,Math.hypot(state.x-p.x,state.z-p.z),1e-6,`projection distance @${tick}`);
    sumSq+=side*side;maxCrossTrack=Math.max(maxCrossTrack,Math.abs(side));sumDistSq+=p.distance**2;maxDistance=Math.max(maxDistance,p.distance);
    const {dry,count}=footprint(lab,state.x,state.z);centers[materialAt(lab,Math.floor(state.x),Math.floor(state.z))]++;
    if(dry){offIceTicks++;if(dry===count)fullyOffIceTicks++;if(lab.hullOnIce(p.x,p.z))offIceWithSafeRouteCenter++;
      if(materialAt(lab,Math.floor(p.x),Math.floor(p.z))==='ground')offIceWithDryRouteCenter++;firstOffIce??={tick,x:state.x,z:state.z,dryContacts:dry,contacts:count};}
    peakSpeed=Math.max(peakSpeed,speed);travelled+=Math.hypot(state.x-prev.x,state.z-prev.z);
    if(tick>1)totalYawDegrees+=Math.abs(((state.yaw-prev.yaw+180)%360+360)%360-180);
    minFriction=Math.min(minFriction,state.friction);maxFriction=Math.max(maxFriction,state.friction);legacyLowFrictionTicks+=Number(state.friction<.98);
    if(view.playing && (mask===undefined || 'safeRetreat' in r)){auditTarget(audit,lab,state,r,oldDisplay);auditDisplay(audit,lab,state,r);oldDisplay=r.p;}
    if(r.p.s+1e-9<lastTarget)targetRegressions++;lastTarget=r.p.s;
    if(p.s<entryS && bendEntrySpeed===null)approachPeak=Math.max(approachPeak,speed);
    if(priorPhysicalS<entryS && p.s>=entryS && bendEntrySpeed===null)bendEntrySpeed=speed;priorPhysicalS=p.s;
    if(name==='wide_u_cut' && ((tick-1)%2===0 || !view.playing)){
      const x=Number(state.x.toFixed(2)),z=Number(state.z.toFixed(2)); if(z>10 && (!apex || Math.abs(x-15)<Math.abs(apex.x-15)))apex={x,z};
    }
    if(name==='quarter'){
      numeric(before.debug,['yawError','steeringSide'],'quarter decision');const q=before.projection;
      const impulse=(-(state.vx-prev.vx*state.friction)*q.tz+(state.vz-prev.vz*state.friction)*q.tx)*Math.sign(before.debug.steeringSide);
      turnImpulses.push(Math.abs(before.debug.yawError)>8 && impulse>0?impulse:0);
    }
    states.push(state);prev=state;
  }
  const ticks=states.length,s=lab.projectRoute(prev.x,prev.z).s,speed=Math.hypot(prev.vx,prev.vz),timedOut=view.playing || autoTicks>=productionLimit;
  const endDistance=Math.hypot(prev.x-end.x,prev.z-end.z),endPlane=(prev.x-end.x)*end.tx+(prev.z-end.z)*end.tz;
  const finished=!timedOut && s>=length-.01 && view.route.progress>=length-.01 && travelled>=length*.85 && endDistance<=Math.max(2,speed*3) && endPlane>=0;
  if(finished)assert.equal(applied.length,injections.length,'finished before exercising all scheduled disturbances');
  assert(ticks>0);const tape=recordTape(lab.exportData(),initial,applied,ticks);
  const masks=verifyTape(physics,lab.terrainAt,JSON.parse(JSON.stringify(tape)),states,maxTicks);
  let maxImpulseResidual=0,maxSRun=0,sRun=0,turningW=0,turningSideImpulse=0,switches=0,lastTurn=0;const keyCounts={w:0,a:0,s:0,d:0};
  for(const [i,mask] of masks.entries()){const k=keys(mask);for(const name of letters)keyCounts[name]+=Number(k[name]);
    // Project the actual change in world velocity onto the post-turn thrust
    // vector. Releasing S while turning is not zero thrust (bare A/D = .005).
    const old=i?states[i-1]:initial,now=states[i],f=Math.fround,angle=f(now.yaw*f(Math.PI/180));
    let thrust=k.a!==k.d && !k.w && !k.s ? f(.005) : 0;
    if(k.w)thrust=f(thrust+f(.04));if(k.s)thrust=f(thrust-f(.005));
    const residual=Math.hypot(now.vx-old.vx*now.friction-physics.mcSin(-angle)*thrust,now.vz-old.vz*now.friction-physics.mcCos(angle)*thrust);
    near(residual,0,1e-10,`applied WASD impulse @${i+1}`);maxImpulseResidual=Math.max(maxImpulseResidual,residual);
    sRun=k.s?sRun+1:0;maxSRun=Math.max(maxSRun,sRun);const turn=Number(k.d)-Number(k.a);
    if(turn && lastTurn && lastTurn!==turn)switches++;if(turn)lastTurn=turn;
    if(k.w && (k.a||k.d) && turnImpulses[i]>0){turningW++;turningSideImpulse+=turnImpulses[i];}
  }
  const metrics={fixtureSha256:hash(map),finished,timedOut,ticks,autoTicks,injectedTicks:applied.length,seconds:ticks/20,tickBudget,productionLimit,
    length,progress:s,progressPerTick:(s-startS)/ticks,progressPerSecond:20*(s-startS)/ticks,rmsCrossTrack:Math.sqrt(sumSq/ticks),maxCrossTrack,
    rmsDistance:Math.sqrt(sumDistSq/ticks),maxDistance,offIceTicks,fullyOffIceTicks,partialOffIceTicks:offIceTicks-fullyOffIceTicks,
    offIceWithSafeRouteCenter,offIceWithDryRouteCenter,centerGroundTicks:centers.ground,centers,firstOffIce,travelled,peakSpeed,endDistance,endPlane,
    targetRegressions,targetAudit:audit,unsafeReport:audit.unsafeReport,chordClaimErrors:audit.chordClaimErrors,retreatClaimErrors:audit.retreatClaimErrors,unsafeDisplay:audit.unsafeDisplay,displayClaimErrors:audit.displayClaimErrors,
    bendEntrySpeed,steadyTurnSpeed:['fast_entry','tight_fast_entry'].includes(name)?Math.sqrt(.04*(name==='fast_entry'?100:40)):null,
    steadyTurnRatio:['fast_entry','tight_fast_entry'].includes(name)&&bendEntrySpeed!==null?bendEntrySpeed/Math.sqrt(.04*(name==='fast_entry'?100:40)):null,
    historicalEntryExcess:name==='fast_entry' && bendEntrySpeed!==null?bendEntrySpeed-1.8:null,approachPeak,appliedKeyTicks:masks.length,maxImpulseResidual,apexZ:apex?.z??null,turningW,turningSideImpulse,minFriction,maxFriction,legacyLowFrictionTicks,keyCounts,maxSRun,
    steeringSignSwitches:switches,totalYawDegrees,replay:{verifiedTicks:ticks,trajectorySha256:stateDigest(states),tapeSha256:hash(tape),tape}};
  for(const [k,v] of Object.entries(metrics))if(typeof v==='number')assert(Number.isFinite(v),`nonfinite metric ${k}`);
  return metrics;
}
export function runCourse({html,name,maxTicks=6000}) {
  const result=drive(html,name,maxTicks),repeat=drive(html,name,maxTicks,true); // fresh HTML realms, caches and controller state
  assert.deepStrictEqual(repeat,result,`non-deterministic physical metrics, state trace or WASD tape: ${name}`);
  result.replay.deterministicRepeat=true;result.geometry=proveGeometry(html,name);return result;
}
