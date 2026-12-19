import assert from 'node:assert/strict';
import {materialAt} from './geometry.mjs';
import {numeric} from './replay.mjs';
// Segment vs open Minkowski-expanded unit tile (zero-area edge touches excluded).
// This is a measurement oracle, independent of the app's column-sweep implementation.
export function sweptIce(lab,a,b){
  numeric(a,['x','z'],'chord origin');numeric(b,['x','z'],'chord end');const h=1.375/2,dx=b.x-a.x,dz=b.z-a.z;
  const loX=Math.floor(Math.min(a.x,b.x)-h),hiX=Math.ceil(Math.max(a.x,b.x)+h);
  const loZ=Math.floor(Math.min(a.z,b.z)-h),hiZ=Math.ceil(Math.max(a.z,b.z)+h);
  for(let x=loX;x<hiX;x++)for(let z=loZ;z<hiZ;z++){
    let lo=0,hi=1;
    if(dx===0){if(a.x<=x-h||a.x>=x+1+h)continue;}else{const u=(x-h-a.x)/dx,v=(x+1+h-a.x)/dx;lo=Math.max(lo,Math.min(u,v));hi=Math.min(hi,Math.max(u,v));}
    if(lo>=hi)continue;
    if(dz===0){if(a.z<=z-h||a.z>=z+1+h)continue;}else{const u=(z-h-a.z)/dz,v=(z+1+h-a.z)/dz;lo=Math.max(lo,Math.min(u,v));hi=Math.min(hi,Math.max(u,v));}
    if(lo<hi && materialAt(lab,x,z)==='ground')return false;
  }return true;
}
export const newAudit=()=>({decisions:0,claims:0,unsafePresented:0,unsupportedOrigins:0,noSafeFoot:0,unsafeReport:0,
  chordClaimErrors:0,retreatClaimErrors:0,retreatsOldUnsafe:0,retreatsOldSafe:0,held:0,displayChecks:0,displayLagTicks:0,displayUnsupportedOrigins:0,displayNoSafeFoot:0,unsafeDisplay:0,displayClaimErrors:0,firstDisplayFailure:null,firstFailure:null,firstSafeRetreat:null});
export function auditTarget(a,lab,boat,route,old){
  const p=route.p,safe=sweptIce(lab,boat,p);a.decisions++;
  function issue(k){a[k]++;a.firstFailure??={kind:k,tick:boat.tick,x:boat.x,z:boat.z,targetS:p.s,reported:route.targetChordSafe??null,measured:safe};}
  if(!safe){a.unsafePresented++;
    if(!sweptIce(lab,boat,boat))a.unsupportedOrigins++;
    else if(!sweptIce(lab,boat,route.projection))a.noSafeFoot++;
    else issue('unsafeReport'); // an actual safe on-route fallback existed
  }
  if('targetChordSafe' in route){a.claims++;if(route.targetChordSafe!==safe)issue('chordClaimErrors');}
  if(typeof lab.safeChord==='function' && (typeof route.targetChordSafe!=='boolean' || lab.safeChord(boat,p)!==safe))issue('chordClaimErrors');
  if(route.targetHeld){a.held++;if(!safe)issue('chordClaimErrors');}
  const back=old && old.s>p.s+1e-9;
  if(back){const oldSafe=sweptIce(lab,boat,old);if(oldSafe)a.retreatsOldSafe++;else{a.retreatsOldUnsafe++;a.firstSafeRetreat??={tick:boat.tick,fromS:old.s,toS:p.s,newChordSafe:safe};}
    if(route.safeRetreat){const e=route.lastSafeRetreat;
      if(oldSafe || !e || e.tick!==boat.tick || e.reason!=='previous-chord-unsafe' || !Number.isFinite(e.fromS) || !Number.isFinite(e.toS) || Math.abs(e.fromS-old.s)>1e-7 || Math.abs(e.toS-p.s)>1e-7 || e.newChordSafe!==safe)issue('retreatClaimErrors');}
  }else if(route.safeRetreat && old && !(old.s>p.s))issue('retreatClaimErrors');
}

// A decision target and an eased on-screen marker are different points. Never
// feed the marker back into the controller, or require it to have caught up.
export function auditDisplay(a,lab,boat,r){
  const d=r.displayP,p=r.p,eps=1e-8;numeric(d,['x','z','s'],'displayP');numeric(p,['x','z','s'],'p');numeric(r,['length'],'route');
  assert(d.s>=-eps && d.s<=r.length+eps && p.s>=-eps && p.s<=r.length+eps && d.s<=p.s+eps,`displayP arc range: ${d.s}, target ${p.s}, length ${r.length}`);
  if(typeof lab.sampleRoute==='function'){const q=lab.sampleRoute(d.s);numeric(q,['x','z'],'sampled displayP');assert(Math.hypot(q.x-d.x,q.z-d.z)<=1e-7,'displayP off route at reported arc length');}
  const measured=sweptIce(lab,boat,d);a.displayChecks++;if(d.s+eps<p.s)a.displayLagTicks++;
  const issue=k=>{a[k]++;a.firstDisplayFailure??={kind:k,tick:boat.tick,displayS:d.s,targetS:p.s,actual:measured,reported:r.displayChordSafe??null};};
  if('displayChordSafe' in r && r.displayChordSafe!==measured)issue('displayClaimErrors');
  if(!measured){if(!sweptIce(lab,boat,boat))a.displayUnsupportedOrigins++;
    else if(sweptIce(lab,boat,p) || sweptIce(lab,boat,r.projection))issue('unsafeDisplay');else a.displayNoSafeFoot++;}
}
