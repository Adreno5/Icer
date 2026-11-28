'use strict';
// Reproduce the goldens using only the sibling release's public build/decide and physics API.
// No private functions are exported or patched. Output is stdout; JUnit only needs the saved CSV.
const fs = require('node:fs'), path = require('node:path'), vm = require('node:vm');
const assert = require('node:assert/strict'), {createHash} = require('node:crypto');
function guidanceRows(source = path.join(__dirname, '../../Website/icer-guidance.js')) {
  const rows = [];
  require(source);
  const {build, decide} = globalThis.IcerGuidance;
  const html = fs.readFileSync(path.join(path.dirname(source), 'index.html'), 'utf8');
  const physics = vm.runInNewContext(/<script id="physics">([\s\S]*?)<\/script>/.exec(html)[1] + '\nIceBoatPhysics26_2');
  const m = physics.MODEL;
  function at(shape, s) {
    // Segments have constant signed heading change per block. Their endpoints and tangents coincide.
    const segments = {line:[[Infinity,0]], right:[[Infinity,1/18]], left:[[Infinity,-1/18]],
      mixed:[[Infinity,1/18]], switch:[[20,0],[12,1/10],[12,-1/8],[Infinity,0]],
      hairpin:[[8,0],[2*Math.PI,1/2],[Infinity,0]]}[shape];
    let x=0, z=0, yaw=0, left=s;
    for (const [len,q] of segments) {
      const ds=Math.min(left,len), end=yaw+q*ds;
      x += q ? (Math.cos(yaw)-Math.cos(end))/q : ds*Math.sin(yaw);
      z += q ? (Math.sin(end)-Math.sin(yaw))/q : ds*Math.cos(yaw);
      if (left<=len) return {s,x,z,tx:Math.sin(end),tz:Math.cos(end),curvature:-q};
      left-=len; yaw=end;
    }
  }
  // Convex physical banks. Testing the two endpoints of the swept axis-aligned hull is exact here.
  function chord(kind,a,b) {
    const h=m.halfWidth;
    if(kind==='west') return Math.min(a.x,b.x)-h >= -0.765625;
    if(kind==='east') return Math.max(a.x,b.x)+h <= 0.765625;
    if(kind==='wall') return Math.max(a.z,b.z)+h <= 1.3125;
    return true;
  }
  rows.push('# JS SHA256 '+createHash('sha256').update(fs.readFileSync(source)).digest('hex'));
  rows.push('case,shape,terrain,s,x,z,vx,vz,yaw,omega,bank,turn,W,S,a0,a1,a2,cost,n,referenceS,previewS,firstYaw,targetYaw,rate,limits,rooms,safeMask');
  const cases = [
    ['slip','line','open',15,.4,15,.1,.9,12,1.2], ['spin','line','open',15,0,15,0,1,0,7],
    ['crosswise','line','open',15,0,15,.1,.3,-90,0], ['one-frame','line','open',99.99,0,99.99,0,2.7,0,0],
    ['right','right','open',3,.2,3,.05,.9,0,1.5], ['left','left','open',3,-.2,3,-.05,.9,0,-1.5],
    ['mixed','mixed','open',15,6,13.5,.4,1.6,-15,-2], ['reverse','right','open',22,12,16,.2,-.3,63,4],
    ['two-frames','line','open',98.1,.15,98.1,0,1.2,9,.1], ['entry-1.7','switch','open',16,.08,16,.03,1.7,3,1],
    ['curvature-flip','switch','open',31.5,6.1,29.1,.7,.36,-46,-2], ['stopped-inner','hairpin','open',10,.9,9.4,0,0,-85,-1],
    ['west-tube','line','west',8,-.02,8,-.05,.9,0,0], ['east-tube','line','east',8,.02,8,.05,.9,0,0],
    ['safe-beats-cost','line','wall',0,0,0,0,.6,0,0], ['mixed-contact','mixed','open',21,11,16.8,.7,.32,-43,1.3],
  ];
  for(const [id,shape,terrain,s,x,z,ux,uz,yaw,rate] of cases) {
    const route=t=>at(shape,t), tile=(bx,bz)=>shape==='mixed'&&bz<17?'ice':'blue';
    const contact=(x,z)=>physics.frictionAt(x,z,tile), f=contact(x,z);
    const raw={x,z,yaw,omega:Math.fround(rate/f),vx:ux/f,vz:uz/f,tick:0};
    const state={x,z,yaw,...physics.retainedMotion(raw,f)};
    const profile=build(100,route,m,contact);
    let referenceS;
    const safe=(a,b)=>{
      // The first body-to-route display chord starts at the actual state and ends at the unclipped reference.
      if(a===state && b.s!==undefined && referenceS===undefined) referenceS=b.s;
      return chord(terrain,a,b);
    };
    const d=decide(profile,state,route(s),m,f,safe,true,keys=>physics.step(raw,keys,tile));
    const best=d.visual.chosen;
    assert(best.safe && Number.isFinite(referenceS));
    const indices=[0,7,11,12,16,24,28,29,30,31,45,46,47,48,63,64,65,profile.count];
    const limits=indices.map(i=>[i,profile.k[i],profile.f[i],profile.limit[i]].join(':')).join(';');
    const rooms=profile.room.flatMap((v,i)=>[[i,v.radius,v.offset].join(':')]).join(';');
    const mask=d.visual.evaluations.reduce((a,e)=>a|(e.safe?1 << ((e.turn+1)*3+(e.w?1:e.s?2:0)):0),0);
    assert(id!=='one-frame'||d.debug.leadTicks===1); assert(id!=='two-frames'||d.debug.leadTicks===2);
    assert(terrain!=='wall'||(!best.w && d.p.s<referenceS && d.visual.evaluations.some(e=>!e.safe)));
    assert(terrain==='open'||terrain==='wall'||profile.room.some(v=>v && v.offset!==0));
    rows.push([id,shape,terrain,s,x,z,state.vx,state.vz,yaw,state.omega,best.bank,best.turn,+best.w,+best.s,
      best.a0,best.a1,best.a2,best.cost,d.debug.leadTicks,referenceS,d.p.s,best.nextYaw,best.targetYaw,d.debug.referenceOmega,limits,rooms,mask].join(','));
  }
  return rows;
}
module.exports = {guidanceRows};
if (require.main === module) console.log(guidanceRows(process.argv[2] && path.resolve(process.argv[2])).join('\n'));
