import assert from 'node:assert/strict';
import {loadLab} from './lab.mjs';
import {bounds,counterpart,fixture,pose,shapeOf} from './cases.mjs';
import {fields,keys,near,stateDigest} from './replay.mjs';
const materials=new Set(['ground','blue','packed','ice']);
export function materialAt(lab,x,z) {const t=lab.terrainAt(x,z);assert(materials.has(t),`unknown terrain at (${x},${z}): ${t}`);return t;}
// Independent *measurement*, not an alternate controller/step. A corner just
// touching a block on an exact integer boundary has zero contact area.
export function footprint(lab,x,z) {
  const h=1.375/2;let dry=0,count=0;
  for(let bx=Math.floor(x-h);bx<Math.ceil(x+h);bx++)for(let bz=Math.floor(z-h);bz<Math.ceil(z+h);bz++){
    count++;if(materialAt(lab,bx,bz)==='ground')dry++;
  }
  const onIce=lab.hullOnIce(x,z);assert.equal(onIce,dry===0,`hull disagrees with contacted cells at (${x},${z})`);
  return {dry,count};
}
export function proveGeometry(html,name) {
  const ref=counterpart(name);if(!ref)return null;
  const a=loadLab(html),b=loadLab(html); a.lab.importData(fixture(ref).map);b.lab.importData(fixture(name).map);
  const {sx,dx,dz}=pose(name),shape=shapeOf(name),[x0,x1,z0,z1]=bounds[shape];let cells=0,iceCells=0;
  for(let x=x0;x<=x1;x++)for(let z=z0;z<=z1;z++){
    const ax=materialAt(a.lab,x,z),bx=materialAt(b.lab,sx===1?x+dx:dx-x-1,z+dz);
    assert.equal(bx,ax,`${name}: transformed terrain mismatch at (${x},${z})`);
    cells++;if(ax!=='ground')iceCells++;
  }
  assert.equal(iceCells,shape==='straight'?752:1143,'frozen raster cell count');
  const length=a.lab.getView().route.length;near(b.lab.getView().route.length,length,1e-8,'transformed arc length');
  for(let i=0;i<=64;i++){
    const s=length*i/64,p=a.lab.sampleRoute(s),q=b.lab.sampleRoute(s);
    for(const [k,want] of Object.entries({x:sx*p.x+dx,z:p.z+dz,tx:sx*p.tx,tz:p.tz,curvature:sx*p.curvature}))near(q[k],want,1e-7,`route[${i}].${k}`);
    // Off-axis query exercises projection and the sign of the transformed normal.
    const x=p.x-1.125*p.tz,z=p.z+1.125*p.tx;
    const u=a.lab.projectRoute(x,z),v=b.lab.projectRoute(sx*x+dx,z+dz);
    for(const [k,want] of Object.entries({x:sx*u.x+dx,z:u.z+dz,s:u.s,distance:u.distance}))near(v[k],want,1e-7,`projection[${i}].${k}`);
    assert.equal(b.lab.hullOnIce(sx*x+dx,z+dz),a.lab.hullOnIce(x,z));
  }
  // Identical open-loop keys (mirrors swap A/D). This is deliberately separate
  // from closed-loop time/error: the controller can see native stroke metadata.
  const initial={x:.25,z:.125,vx:0,vz:0,yaw:0,omega:0,tick:0,friction:1};
  const reflected={...initial,x:sx*initial.x+dx,z:initial.z+dz};
  const left=[],right=[];let u=initial,v=reflected,uniformA=initial,uniformB=reflected;
  let maxPositionError=0,maxCorrectedPositionError=0,maxFrictionAsymmetry=0,mixedContactTicks=0;
  let ex=0,ez=0,evx=0,evz=0,omegaBound=0,yawBound=0,velocityBound=0,positionBound=0;
  const colocated=sx===1 && dx===0 && dz===0,ulp=2**-23,trigBin=2*Math.PI/65536;
  const heading=yaw=>{const angle=Math.fround(yaw*Math.fround(Math.PI/180));return [a.physics.mcSin(-angle),a.physics.mcCos(angle)];};
  const blue=()=>'blue';
  for(let i=0;i<64;i++){
    const k=keys(i<17?1:i<21?9:i<30?1:i<35?3:i<48?1:4),j=sx===1?k:{...k,a:k.d,d:k.a};
    const old=u,h=footprint(a.lab,u.x,u.z),hMirror=footprint(b.lab,sx*u.x+dx,u.z+dz);
    assert.deepEqual(h,hMirror,'mapped contact multiplicity');
    assert.deepEqual(h,footprint(b.lab,v.x,v.z),'fixed edge tape changed contact multiplicity');
    if(h.dry>0 && h.dry<h.count)mixedContactTicks++;
    u=a.physics.step(u,k,a.lab.terrainAt);v=b.physics.step(v,j,b.lab.terrainAt);
    const df=Math.abs(v.friction-u.friction),rawError=Math.hypot(v.x-(sx*u.x+dx),v.z-(u.z+dz));
    left.push(u);right.push(v);maxFrictionAsymmetry=Math.max(maxFrictionAsymmetry,df);maxPositionError=Math.max(maxPositionError,rawError);
    assert.equal(v.tick,i+1);assert.equal(u.tick,v.tick);
    if(colocated){for(const f of fields)assert.equal(u[f],v[f],`colocated real edge @${v.tick}.${f}`);}
    else if(sx===1){
      near(rawError,0,1e-10,'translated real-edge positions');
      for(const f of ['vx','vz','friction','yaw','omega'])near(v[f],u[f],1e-12,`translated real-edge ${f}`);
    }else{
      // Same contacts, different float32 summation order. Propagate the measured
      // retention difference, float yaw rounding and at most two trig-table bins;
      // no historical byte digest or fitted controller time is a physical budget.
      near(df,0,h.count*ulp,'mirrored contact retention');
      omegaBound=u.friction*omegaBound+df*Math.abs(old.omega)+4*ulp*Math.max(1,Math.abs(u.omega));
      yawBound+=omegaBound+2*ulp*Math.max(1,Math.abs(u.yaw));
      near(v.omega,-u.omega,omegaBound,'mirrored real-edge omega');near(v.yaw,-u.yaw,yawBound,'mirrored real-edge yaw');
      const thrust=Math.abs(Math.fround(k.w ? .04 : -.005)); // this tape uses W or S (never both)
      velocityBound=v.friction*velocityBound+df*Math.hypot(old.vx,old.vz)+thrust*(2*trigBin+yawBound*Math.PI/180)+1e-14;
      positionBound+=velocityBound+1e-12;
      near(Math.hypot(v.vx+u.vx,v.vz-u.vz),0,velocityBound,'mirrored real-edge velocity');near(rawError,0,positionBound,'mirrored real-edge position');
    }
    // Separately isolate trig quantization on uniform ice, with the *same* hard
    // turning tape. Native cosine truncates after adding the quarter-turn offset.
    uniformA=a.physics.step(uniformA,k,blue);uniformB=b.physics.step(uniformB,j,blue);
    const aa=uniformA,bb=uniformB;near(aa.friction,bb.friction,colocated?0:1e-12,'uniform retention');
    near(bb.yaw,sx*aa.yaw,1e-10,'uniform yaw');near(bb.omega,sx*aa.omega,1e-10,'uniform omega');
    if(sx===-1){const f=heading(aa.yaw),g=heading(-aa.yaw),thrust=Math.fround(k.w ? .04 : -.005);
      evx=evx*aa.friction+thrust*(g[0]+f[0]);evz=evz*aa.friction+thrust*(g[1]-f[1]);ex+=evx;ez+=evz;}
    const corrected=Math.hypot(bb.x-(sx*aa.x+dx)-ex,bb.z-(aa.z+dz)-ez);
    maxCorrectedPositionError=Math.max(maxCorrectedPositionError,corrected);
    near(corrected,0,1e-10,`uniform quantized position @${i+1}`);
    near(bb.vx-sx*aa.vx,evx,1e-12,'uniform vx');near(bb.vz-aa.vz,evz,1e-12,'uniform vz');
  }
  assert(mixedContactTicks>0,'edge tape never touched two materials');
  return {reference:ref,cells,iceCells,routeAndProjectionSamples:65,openLoopTicks:64,uniformIceTicks:64,
    mixedContactTicks,maxPositionError,maxCorrectedPositionError,maxFrictionAsymmetry,
    referenceTraceSha256:stateDigest(left),transformedTraceSha256:stateDigest(right)};
}
