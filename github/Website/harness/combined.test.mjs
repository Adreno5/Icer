import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import {loadLab} from './lab.mjs';
import {footprint} from './geometry.mjs';
import {recordTape,verifyTape} from './replay.mjs';

const html = fs.readFileSync(new URL('../index.html',import.meta.url),'utf8');
// Contact changes only when a hull edge crosses a block boundary.
// Check both the boundary and each open interval independently of the planner.
function checkSweep(lab,a,b) {
  const cuts = [0,1];
  for (const axis of ['x','z']) for (const side of [-.6875,.6875]) {
    const x = a[axis]+side, y = b[axis]+side;
    for (let k=Math.ceil(Math.min(x,y)); k<Math.max(x,y); k++) cuts.push((k-x)/(y-x));
  }
  cuts.sort((x,y)=>x-y);
  for (let i=1;i<cuts.length;i++) for (const t of [cuts[i],(cuts[i-1]+cuts[i])/2]) {
    const x = a.x+t*(b.x-a.x), z = a.z+t*(b.z-a.z);
    let ice = false;
    for(let u=Math.floor(x-.6875);u<Math.ceil(x+.6875);u++)
      for(let v=Math.floor(z-.6875);v<Math.ceil(z+.6875);v++)
        ice ||= lab.terrainAt(u,v)!=='ground';
    assert(ice,`lost ice at tick ${a.tick} + ${t}`);
  }
}
function drive(map,live) {
  const {lab,physics,start,startPath} = loadLab(html);
  const goal = map.routes.at(-1).points[3];
  lab.importData(live ? {...map,routes:[]} : map);
  (live ? startPath : start)();
  const initial = lab.getState(), states = [], impacts = [];
  let previous = initial, view = lab.getView(), partial = 0;
  assert(view.playing);
  while(view.playing && states.length<800) {
    const s = lab.autoTick();
    assert.equal(s.tick,previous.tick+1);
    checkSweep(lab,previous,s);
    const {dry,count} = footprint(lab,s.x,s.z);
    assert(dry<count);
    if(dry) partial++;
    if(Math.abs(s.x-previous.x-s.vx)>1e-6 && s.vx===0 && Math.abs(previous.vx)>.1)
      impacts.push(s.tick);
    states.push(s);
    previous=s;
    view=lab.getView();
  }
  assert(!view.playing && !view.route.liveSafetyStop);
  assert.equal(view.route.progress,view.route.length);
  assert(Math.hypot(previous.x-goal.x,previous.z-goal.z)<1.5,'wrong physical finish');
  assert(states.some(s=>s.z>111 && s.x>100),'missed the far turn');
  assert(states.some(s=>s.x>105 && s.z<110),'missed the return');
  const tape = recordTape(lab.exportData(),initial,[],states.length);
  const masks = verifyTape(physics,lab.terrainAt,tape,states,800);
  for(const tick of impacts) assert(masks.slice(tick,tick+10).some(mask=>mask&1),'no W after impact');
  return {ticks:states.length,partial,impacts};
}
for (const type of ['ice','packed','blue']) for (const live of [false,true]) {
  test(`3-wide ${type}, ${live?'generated':'drawn'} route`,t=>{
    const map = JSON.parse(fs.readFileSync(new URL(`data/combined-3-${type}.json`,import.meta.url)));
    assert(map.curves.every(c=>c.width===3 && c.type===type));
    const wall = drive(map,live);
    const open = drive({...map,obstacles:map.obstacles.filter(o=>o.type!=='wall')},live);
    t.diagnostic(JSON.stringify({wall,open}));
    assert(wall.ticks<open.ticks);
  });
}

const pt=([x,z])=>({x:x+.5,z:z+.5});
const segment=(...pts)=>({points:pts.map(pt)});
const lerp=([x,z],[u,v],t)=>[x+(u-x)*t,z+(v-z)*t];
const line=(a,b)=>segment(a,lerp(a,b,1/3),lerp(a,b,2/3),b);
function vCourse(type='blue',wall=true,width=12,dist=90){
 const routes=[line([-22,0],[-5,dist-12]),segment([-5,dist-12],[-1,dist+4],[1,dist+4],[5,dist-12]),line([5,dist-12],[22,0])];
 const curves=routes.map(s=>({...s,width,type}));
 const obstacles=wall?Array.from({length:28},(_,i)=>({x:i-14,z:dist+Math.ceil(width/2)+1,type:'wall'})):[];
 return {version:3,subtickResolution:.2,subtickPhase:0,sequenceStartPhase:0,spawn:{...routes[0].points[0],yaw:-Math.atan2(17,dist-12)*180/Math.PI},curves,tiles:[],routes,obstacles,sequence:[]};
}

test('blue ice hairpin: rotate before contact and accelerate away',t=>{
  function run(map) {
    const {lab,physics,start}=loadLab(html);
    lab.importData(map);
    start();
    const states=[], initial=lab.getState();
    let prev=initial;
    while(lab.getView().playing && states.length<400) {
      const s=lab.autoTick();
      checkSweep(lab,prev,s);
      states.push(s);
      prev=s;
    }
    const view=lab.getView();
    assert.equal(view.route.progress,view.route.length);
    assert(!view.playing);
    const masks=verifyTape(physics,lab.terrainAt,recordTape(lab.exportData(),initial,[],states.length),states,400);
    return {states,masks,initial};
  }
  const {states,masks,initial}=run(vCourse());
  const open=run(vCourse('blue',false));
  const i=states.findIndex((s,i)=>i && states[i-1].vz>.5 && s.vz===0);
  assert(i>0);
  const rotation=Math.abs(states[i].yaw-initial.yaw);
  assert(Math.abs(rotation-180)<20);
  assert(masks[i+1]&1);
  assert(states[i+1].vz<0);
  assert(states.length<open.states.length);
  t.diagnostic(JSON.stringify({rotation,impact:states[i].tick,wall:states.length,open:open.states.length}));
});
