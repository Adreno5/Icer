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

test('automatic path generation discovers a supported straight without crossing the dry gap', () => {
  const {lab,startPath,physics}=loadLab(html(pages[0])); const {map}=fixture('straight_blue_w6');
  map.routes=[]; map.curves=[]; map.tiles=[];
  for(let x=-2;x<2;x++)for(let z=-4;z<38;z++)if(z!==20)map.tiles.push({x,z,type:'blue'});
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
