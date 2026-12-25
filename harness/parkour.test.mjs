import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {test} from 'node:test';
import {loadLab} from './lab.mjs';
import '../Icer3D/icer-parkour.js';
import '../Icer3D/icer-course.js';
import '../Icer3D/icer-driver.js';
import '../Icer3D/icer-experiments.js';

const {Volume,actions,idle,startState,H} = IcerParkour;
const {sample,terrain,profiles,replay} = IcerExperiments;
const {solve,validate,focus} = IcerDriver;
const html=readFileSync(new URL('../index.html',import.meta.url),'utf8');
const start={x:.5,y:0,z:.5,yaw:0};

function drive(map) {
  for(const options of profiles) {
    const r=solve(map,options);
    if(r.ok) return replay(map,r.keys);
  }
  assert.fail('No complete replay');
}

test('the embedded lab runs the tested physics, generator, solver and worker code',()=>{
  const engine=html.split('<script id="icer-3d-engine">')[1].split('</script>')[0].trim();
  const source=['parkour','course','driver','experiments']
    .map(name=>readFileSync(new URL('../Icer3D/icer-'+name+'.js',import.meta.url),'utf8').trim()).join('\n');
  assert.equal(engine.replaceAll('\r\n','\n'),source.replaceAll('\r\n','\n'));
});

test('unpowered boats fall from a lip, never rise or cross unknown terrain',()=>{
  const field=new Volume([{x:0,y:-1,z:0,type:'ice'},{x:0,y:-4,z:3,type:'blue'}]);
  let s=field.step({...startState(start),vz:1.3},idle);
  assert.equal(s.y,0);
  assert.equal(field.sample(s).kind,'air');
  s=field.step(s,idle);
  assert.equal(s.y,-.04);
  assert.equal(s.vy,-.04);
  assert.equal(new Volume([],[{x:0,z:2}]).step({...startState(start),vz:3},idle),null);
  for(const name of ['gap','rise'])for(const options of profiles)
    assert.equal(solve(sample(name),options).ok,false,name);
});

test('swept hull catches webs on both axis orders and respects height',()=>{
  for(const [x,z] of [[0,2],[2,0]]) {
    const f=new Volume([{x,z,y:0,type:'web'}]);
    const move={...startState(start),vy:.04,vx:x?3:1,vz:z?3:1};
    const s=f.step(move,idle);
    assert(s.webbed);
    assert(!f.step({...move,y:1},idle).webbed);
    const after=f.step(s,idle);
    assert.equal(after.vx,0);
    assert.equal(after.vz,0);
    assert(Math.abs(after.x-s.x-s.vx*Math.fround(.9)*.25)<1e-7);
  }
  const map=sample('web');
  for(const {at} of drive(map))for(const b of map.blocks.filter(b=>b.type==='web'))
    assert(Math.abs(at.x-b.x-.5)>=.5+H||Math.abs(at.z-b.z-.5)>=.5+H);
});

test('60 consecutive bubble ticks trigger the two distinct surface effects',()=>{
  for(const name of ['up','down']) {
    const map=sample(name),f=validate(map);
    let s=startState(map.spawn);
    for(let i=1;i<60;i++){
      s=f.step(s,idle);
      assert.equal(s.bubbleTime,60-i);
      assert.equal(s.ejected,false);
    }
    assert.equal(f.step({...s,z:6,y:-.5},idle)?.bubbleTime,0);
    s=f.step(s,idle);
    if(name==='up')assert.equal(s.vy,.6);
    else assert(s.vy<-.65&&s.ejected);
    const frames=drive(map);
    assert(frames.every(e=>!e.at.ejected));
    if(name==='up')assert(frames.some(e=>e.at.vy===.6));
    else assert(frames.length<60);
  }
  const wet=drive(sample('river'));
  assert(wet.some(e=>e.kind==='air')&&wet.some(e=>e.kind==='water'));
});

test('a dirt margin can touch the rim, never the centre or a shortcut',()=>{
  const blocks=[];
  for(let z=-3;z<22;z++)for(let x=-1;x<=1;x++)
    blocks.push({x,y:-1,z,type:x?'ground':'packed'});
  const map={version:4,spawn:start,blocks,goal:{x0:0,x1:1,y:0,z0:17,z1:20}};
  const field=validate(map);
  assert(field.sample(start).friction<.98);
  assert.equal(focus(field,startState(start)),1);
  assert(drive(map).every(({at})=>at.x>=0&&at.x<1));
  blocks.find(b=>b.x===0&&b.z===10).type='ground';
  const cut=validate(map);
  assert(!cut.clear({...start,z:9.75},{...start,z:11.25},0));
  assert.equal(solve(map).ok,false);
});

test('the boat actually moves onto a faster lane, in both directions',()=>{
  for(const mirror of [true,false]){
    const map=IcerCourse.rotate(sample('blue'),0,mirror);
    const frames=drive(map);
    const pose=frames.find(f=>f.at.z>=32).at;
    assert(validate(map).sample(pose).friction>.988);
    assert(focus(validate(map),startState(map.spawn))<.2);
  }
});

test('flat editor keeps banks in 3D and does not bend away from a long strip of blue ice',()=>{
  for(const sign of [-1,1]){
    const {lab,startPath}=loadLab(html);
    const tiles=[];
    for(let x=-6;x<=6;x++)for(let z=-4;z<=95;z++)
      tiles.push({x,z,type:x*sign>=1&&x*sign<=4&&z>=5?'blue':'packed'});
    tiles.push({x:7,z:6,type:'ground'});
    lab.importData({version:3,subtickResolution:.2,subtickPhase:0,sequenceStartPhase:0,spawn:start,
      tiles,obstacles:[],routes:[],curves:[],sequence:[]});
    startPath();
    for(let d=12;d<90;d+=.5) {
      const p=lab.sampleRoute(d),x=(p.x-.5)*sign;
      assert(x>=.5+H&&x<=4.5-H,JSON.stringify(p));
    }
    for(let t=0;t<100&&lab.getState().z<32&&lab.getView().playing;t++)lab.autoTick();
    assert(lab.getState().z>=32&&lab.getState().friction>.988);
    assert(lab.volumeMap().blocks.some(b=>b.x===7&&b.z===6&&b.type==='ground'));
  }
});

test('single-tile candles, bars and cake can be negotiated without falling to the lower track',()=>{
  const map=sample('narrow');
  const frames=drive(map);
  assert(frames.every(e=>e.at.y===0));
  assert(frames.some(e=>Math.abs(e.at.x-.5)>1));
});

test('single-tile parkour with gaps, corners and drops stays supported every tick',()=>{
  const map=sample('thin'),field=validate(map);
  const frames=drive(map);
  let air=0;
  for(let i=0;i<frames.length;i++){
    const {at,kind}=frames[i];
    assert(!at.ejected&&!at.webbed&&!at.bank&&at.tick===i);
    assert.notEqual(kind,'dry');assert.notEqual(kind,'unknown');
    assert.notEqual(field.sample(at).kind,'dry');
    if(kind==='air'){
      air++;
      assert(i+1<frames.length,'ended in the air');
      assert(frames[i+1].at.y<=at.y+1e-9,'air rose instead of falling');
    }else if(i>0&&frames[i-1].kind==='air'){
      assert(kind==='ice'||kind==='water','air run did not land on support');
    }
  }
  assert(air>0&&air<=frames.length/2,'unexpected air time on thin parkour');
  assert(frames.at(-1).at.x>=14&&frames.at(-1).at.x<15);
  assert(frames.at(-1).at.z>=35&&frames.at(-1).at.z<37);
  assert.equal(frames.at(-1).at.y,-4);
});

test('a stopped hull whose centre hangs over a one-tile gap still crosses the gap',()=>{
  const blocks=[];
  for(let z=0;z<3;z++)blocks.push({x:0,y:-1,z,type:'blue'});
  for(let z=4;z<15;z++)blocks.push({x:0,y:-1,z,type:'blue'});
  const map={version:4,spawn:{x:.5,y:0,z:3.1,yaw:0},
    goal:{x0:0,x1:1,z0:12,z1:15,y:0},blocks};
  const field=validate(map);
  assert.equal(field.sample(map.spawn).kind,'ice');
  const frames=drive(map);
  assert(frames.every(e=>e.kind==='ice'&&e.at.y===0),'hull left support while bridging the gap');
  assert(frames.some(e=>Math.abs(e.at.x-.5)>.15||Math.abs(e.at.z-3.5)<.6),'never bridged the gap');
  const last=frames.at(-1).at;
  assert(last.z>=12&&last.z<15);
});

for(const kind of ['drops','mixed','islands'])test(kind+' enumeration, independent search and replay',()=>{
  const events=[];
  const {map,proof,stats}=IcerCourse.generate({kind,seed:5510897,legs:5,depth:2,report:e=>events.push(e)});
  assert(IcerCourse.replay(map,proof)?.finished);
  assert(stats.traces>=81*5);
  assert.equal(stats.traces,events.filter(e=>e.stage==='try').length);
  assert.equal(events.at(-1).stage,'verified');
  assert(stats.decoys>0);
  const blind=terrain({...map,proof,seed:5,route:[0],stats});
  assert.deepEqual(Object.keys(blind).sort(),['blocks','goal','spawn','version']);
  assert.deepEqual(terrain({...map,blocks:[...map.blocks].reverse()}),blind);
  assert.deepEqual(IcerExperiments.build({kind,seed:5510897,legs:5,depth:2}).map,blind);
  assert(drive(blind).length>1);
});

test('manual impulse matches the 2D float implementation on a uniform sheet',()=>{
  const {physics}=loadLab(html);
  for(const type of ['blue','packed','ice']){
    const map=sample('blue');
    map.blocks.forEach(b=>b.type=type);
    const f=validate(map);
    for(const k of actions){
      const before={...startState(start),yaw:-42.3,omega:1.2,vx:.1,vz:.2};
      const flat=physics.step(before,k,()=>type);
      const actual=f.step(before,k);
      for(const axis of ['x','z','vx','vz','yaw','omega'])assert.equal(actual[axis],flat[axis],axis);
    }
  }
});
