import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import {loadLab} from './lab.mjs';
import {fixture} from './cases.mjs';
import {sweptIce} from './target.mjs';

const pages = ['../index.html','../github/Website/index.html','../github/Minecraft Mod/Website/index.html'];
const html = path => fs.readFileSync(new URL(path,import.meta.url),'utf8');
const point = ([x,z]) => ({x,z});
const segment = points => ({points:points.map(point)});
const keys = {w:true,a:false,s:false,d:false};

for (const path of pages) test(`public centreline diagnostic is isolated from the moving boat and the painted world: ${path}`, () => {
  const {lab} = loadLab(html(path)); const {map} = fixture('bend_blue_w8');
  map.curves=[{...segment([[0,-10],[0,40],[0,90],[0,150]]),type:'packed',width:96}];
  lab.importData(map);
  for(let i=0;i<40;i++)lab.step(keys);
  const before = JSON.stringify(lab.exportData()), state = JSON.stringify(lab.getState());
  assert.ok(lab.getState().vz>1);
  assert.equal(lab.terrainAt(-15,16),'packed');
  assert.equal(lab.demoCenterline(),'ok');
  assert.equal(lab.terrainAt(-15,16),'packed');
  assert.equal(JSON.stringify(lab.getState()),state);
  assert.equal(JSON.stringify(lab.exportData()),before);
});

test('any positive route can cross its finish plane in a single physical tick', () => {
  const {lab,start}=loadLab(html(pages[0])); const {map}=fixture('straight_blue_w6');
  const length=.01; map.routes=[segment([[0,0],[0,length/3],[0,2*length/3],[0,length]])];
  lab.importData(map); start(); assert(lab.getView().playing);
  const boat=lab.autoTick(), view=lab.getView();
  assert.equal(boat.tick,1); assert(boat.z>length); assert.equal(view.playing,false);
  assert.equal(view.route.progress,view.route.length);
});

test('a returning route with an identical spawn and finish does not end on its first crossing', () => {
  const {lab,start}=loadLab(html(pages[0])); const {map}=fixture('straight_blue_w6');
  const r=18, k=4/3*Math.tan(Math.PI/8)*r;
  map.routes=[[[0,0],[0,k],[r-k,r],[r,r]],[[r,r],[r+k,r],[2*r,k],[2*r,0]],
    [[2*r,0],[2*r,-k],[r+k,-r],[r,-r]],[[r,-r],[r-k,-r],[0,-k],[0,0]]].map(segment);
  map.curves=map.routes.map(curve=>({...curve,width:20,type:'blue'})); lab.importData(map); start();
  lab.autoTick(); let v=lab.getView(),limit=500; assert(v.playing); assert(v.route.progress<v.route.length/4);
  while(v.playing && --limit){lab.autoTick();v=lab.getView();}
  assert(!v.playing); assert.equal(v.route.progress,v.route.length);
});

test('automatic path generation stops before a gap wider than the hull', () => {
  const {lab,startPath,physics}=loadLab(html(pages[0])); const {map}=fixture('straight_blue_w6');
  map.routes=[]; map.curves=[]; map.tiles=[];
  for(let x=-2;x<2;x++)for(let z=-4;z<38;z++)if(z!==20 && z!==21)map.tiles.push({x,z,type:'blue'});
  lab.importData(map); startPath(); let v=lab.getView(); assert(v.playing && v.route.length>0);
  let old=lab.getState(),ticks=0;
  while(v.playing && ticks++<300){
    const now=lab.autoTick(); v=lab.getView();
    // Route generation must not join disconnected ice. Inertia is a separate actual sweep.
    const end=lab.sampleRoute(v.route.length); assert(end.z+physics.HALF_WIDTH<=20+Number.EPSILON*20);
    assert(sweptIce(lab,old,now));
    old=now;
  }
  assert(!v.playing); assert(v.route.length>10); assert(old.z+physics.HALF_WIDTH<=20);
  assert(v.route.progress<v.route.length,'a blocked next tick is not a physical finish');
});

function iceTrack(tiles,yaw=0,obstacles=[],z=.5) {
  const app=loadLab(html(pages[0]));
  const spawn={x:.5,z,yaw};
  app.lab.importData({version:3,subtickResolution:.2,subtickPhase:0,sequenceStartPhase:0,spawn,tiles,obstacles,curves:[],routes:[],sequence:[]});
  app.startPath();
  return app.lab;
}

for(const sign of [-1,1]) test(`one-tile diagonal leads off a small pad, direction ${sign}`,()=>{
  const tiles=[];
  for(let z=-1;z<=14;z++) for(let x=-14;x<=14;x++)
    if(z<=1 ? Math.abs(x)<=1 : x===sign*z) tiles.push({x,z,type:'blue'});
  const lab=iceTrack(tiles,-45*sign);
  assert(lab.getView().playing);
  assert(lab.sampleRoute(lab.getView().route.length).z>13);
  for(let i=0;i<300 && lab.getView().playing;i++) lab.autoTick();
  assert(lab.getState().z>13);
  assert.equal(lab.getView().route.progress,lab.getView().route.length);
});

test('cross a missing row while still supported, without joining a parallel lane',()=>{
  const tiles=[];
  for(let z=-4;z<40;z++) {
    if(z!==7 && z<18) tiles.push({x:0,z,type:'packed'});
    tiles.push({x:2,z,type:'packed'});
  }
  const lab=iceTrack(tiles);
  assert(lab.getView().playing);
  const end=lab.sampleRoute(lab.getView().route.length);
  assert(end.z>16 && end.z<=18 && end.x===.5,JSON.stringify(end));
  for(let i=0;i<300 && lab.getView().playing;i++) lab.autoTick();
  assert(lab.getState().z>16);
});

test('a bend changes the crossing direction and a real obstruction closes the gap',()=>{
  const tiles=[];
  for(let z=-4;z<=10;z++) tiles.push({x:0,z,type:'blue'});
  for(let x=1;x<=18;x++) if(x!==8) tiles.push({x,z:10,type:'blue'});
  for(const topY of [-.5,0,1/16]) {
    const lab=iceTrack(tiles,0,[{x:8,z:10,type:'block',topY}]);
    const end=lab.sampleRoute(lab.getView().route.length);
    assert(topY>0 ? end.x<8 : end.x>17,JSON.stringify(end));
  }
});

test('a missing diagonal tile and a start over the seam both have continuous support',()=>{
  for(const diagonal of [true,false]) {
    const tiles=[];
    for(let z=-2;z<=15;z++) if(z!==6) tiles.push({x:diagonal?z:0,z,type:'blue'});
    const lab=iceTrack(tiles,diagonal ? -45 : 0,[],diagonal ? .5 : 6.5);
    assert(lab.getView().playing);
    assert(lab.sampleRoute(lab.getView().route.length).z>14);
  }
});

test('a straight road stays centred through an inset chevron, dots and a transverse seam',()=>{
  for (const diagonal of [false,true]) {
    const tiles=[];
    for(let x=-6;x<=42;x++) for(let z=-5;z<=36;z++) {
      const across=diagonal ? x-z : x;
      if(Math.abs(across)>(diagonal ? 7 : 5)) continue;
      const mark=diagonal ? (x===8 && z>=8 && z<=11 || z===8 && x>=8 && x<=11 ||
        x===z && z>=10 && z<=15) : (z===8+Math.abs(x) && Math.abs(x)<=3 ||
        x===0 && z>=12 && z<=16 || z===22);
      if(!mark) tiles.push({x,z,type:'blue'});
    }
    const lab=iceTrack(tiles,diagonal ? -45 : 0);
    assert(lab.getView().playing);
    for(let s=0;s<=(diagonal ? 32 : 26);s+=.25) {
      const p=lab.sampleRoute(s);
      assert(Math.abs(p.x-(diagonal ? p.z : .5))<.25,JSON.stringify(p));
    }
    for(let i=0;i<260 && lab.getState().z<24 && lab.getView().playing;i++) lab.autoTick();
    assert(lab.getState().z>=24,JSON.stringify(lab.getState()));
  }
});

test('a staggered crossing cannot skip the far turn of a return lane',()=>{
  for(const sign of [-1,1]) {
    const tiles=[];
    for(let z=-10;z<=15;z++) for(let x=-1;x<=5;x++)
      if(x!==2 || z>=13) tiles.push({x:x*sign,z,type:'blue'});
    const lab=iceTrack(tiles);
    const length=lab.getView().route.length;
    assert(lab.getView().playing && lab.sampleRoute(length).z < -6);
    assert(Array.from({length:Math.ceil(length)},(_,s)=>lab.sampleRoute(s)).some(p=>p.z>13));
  }
});

test('short and staggered single tiles remain drivable even when every node is partial',()=>{
  for(const [dx,dz,n] of [[0,1,2],[0,1,3],[0,2,3],[1,1,3],[1,2,7],[2,2,6],[0,2,10]]) {
    const tiles=Array.from({length:n},(_,i)=>({x:i*dx,z:i*dz,type:'blue'}));
    const lab=iceTrack(tiles,-Math.atan2(dx,dz)*180/Math.PI);
    assert(lab.getView().playing);
    for(let i=0;i<300 && lab.getView().playing;i++) lab.autoTick();
    const {route,playing}=lab.getView();
    assert(!playing && route.progress===route.length);
    assert(Math.hypot(lab.getState().x-.5-(n-1)*dx,lab.getState().z-.5-(n-1)*dz)<.5);
  }
});
