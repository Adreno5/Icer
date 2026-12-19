import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import {loadLab} from './lab.mjs';

const html = fs.readFileSync(new URL('../index.html',import.meta.url),'utf8');
const cell = (x,z,type='block') => ({x,z,type});
const h = 11/16;
function scene(obstacles, state={}) {
  const app = loadLab(html);
  const data = app.lab.exportData();
  data.obstacles = obstacles;
  data.boat = {...data.boat, ...state};
  app.lab.importData(data);
  return app;
}

test('a fast hull stops at each real face, keeps turning, and can move away', () => {
  for (const [type,inset] of [['block',0],['fence',6/16],['wall',4/16]]) {
    const {lab,physics} = scene([cell(0,3,type)],{x:.5,vz:9,omega:3,yaw:0});
    const start = lab.getState(), result = lab.step({});
    assert.equal(result.z,3+inset-h);
    assert.equal(result.vz,0);
    assert.equal(result.omega,Math.fround(3*result.friction));
    assert.equal(result.yaw,result.omega);
    assert.equal(lab.terrainAt(0,3),'blue');
    assert.deepEqual(physics.step(start,{},lab.terrainAt),result);
    assert.ok(lab.step({s:true}).z < result.z);
  }
});

test('collision tops relative to ice only block above the surface', () => {
  const state = {x:.5,vz:6};
  for (const topY of [-.5,0,1/16]) {
    const {lab}=scene([{...cell(0,3),topY}],state);
    assert.equal(lab.safeChord(stateAt(0),stateAt(5)),topY<=0);
    const result=lab.step({});
    assert.equal(result.z,topY<=0 ? 6*result.friction : 3-h);
    assert.equal(lab.exportData().obstacles[0].topY,topY);
  }
  function stateAt(z) { return {x:.5,z}; }
  assert.throws(()=>scene([{...cell(0,3),topY:'0'}]));
});

test('same kinds and full blocks connect, fences and walls stay separate', () => {
  for (const type of ['fence','wall']) {
    for (const neighbor of ['block','fence','wall']) {
      const {lab} = scene([cell(0,3,type),cell(1,3,neighbor)]);
      const boxes = lab.terrainAt.collisionBoxes(.5,3.5,0,0);
      assert.equal(boxes.some(([l,t,r,b])=>l<.98 && r>.98 && t<3.5 && b>3.5),
        neighbor === 'block' || type === neighbor);
    }
  }
});

test('a straight wall has narrower sides than its ends and corners', () => {
  const row = [-2,-1,0,1,2].map(x=>cell(x,3,'wall'));
  const state = {x:.5,vz:5};
  assert.equal(scene(row,state).lab.step({}).z,3+5/16-h);
  assert.equal(scene(row.slice(0,3),state).lab.step({}).z,3+4/16-h);
  assert.equal(scene([...row.slice(0,3),cell(0,4,'wall')],state).lab.step({}).z,3+4/16-h);
});

test('impact drops only the blocked component, flush travel is free, a corner stops both', () => {
  const row = [-2,-1,0,1,2,3].map(z=>cell(-3,z));
  const {lab} = scene(row,{vx:-5,vz:1});
  const a = lab.step({});
  assert.equal(a.x,-2+h);
  assert.equal(a.vx,0);
  assert.equal(a.vz,a.friction);
  assert.equal(a.z,a.vz);
  const b = lab.step({});
  assert.equal(b.x,a.x);
  assert.ok(b.z > a.z);
  const corner = scene([...row,cell(-2,2)],{vx:-5,vz:4}).lab.step({});
  assert.deepEqual([corner.x,corner.z,corner.vx,corner.vz],[-2+h,2-h,0,0]);
});

test('vanilla moves the larger axis first, X first on a tie', () => {
  const obstacle = [cell(2,2)];
  const tie = scene(obstacle,{vx:2,vz:2}).lab.step({});
  assert.equal(tie.z,2-h);
  assert.equal(tie.x,2*tie.friction);
  const zFirst = scene(obstacle,{vx:2,vz:2.1}).lab.step({});
  assert.equal(zFirst.x,2-h);
  assert.equal(zFirst.z,2.1*zFirst.friction);
});

test('the same empty cell fits between posts but is too narrow between full blocks', () => {
  for (const type of ['fence','wall','block']) {
    const {lab} = scene([cell(-1,2,type),cell(1,2,type)],{x:.5,vz:5});
    assert.equal(lab.safeChord({x:.5,z:0},{x:.5,z:5}),type !== 'block');
    const a = lab.step({});
    assert.equal(a.z,type === 'block' ? 2-h : 5*a.friction);
  }
});

test('round trip rebuilds connections, malformed maps are atomic, legacy maps clear obstacles', () => {
  const {lab} = scene([cell(-2,-3,'wall'),cell(-1,-3,'wall')]);
  const data = lab.exportData();
  lab.importData(JSON.parse(JSON.stringify(data)));
  assert.deepEqual(lab.exportData().obstacles,data.obstacles);
  for (const bad of [cell(0,0),cell(2.2,3),cell(1,2,'bad')]) {
    assert.throws(()=>lab.importData({...data,obstacles:[bad]}));
    assert.deepEqual(lab.exportData().obstacles,data.obstacles);
  }
  delete data.obstacles;
  lab.importData(data);
  assert.equal(lab.exportData().obstacles.length,0);
});

test('a generated route ending flush with a wall can finish without crossing it', () => {
  const {lab,startPath} = loadLab(html);
  const data = lab.exportData();
  data.tiles = [];
  for (let x=-2;x<2;x++) {
    data.obstacles.push(cell(x,-15,'wall'));
    for (let z=-30;z<4;z++) data.tiles.push(cell(x,z,'blue'));
  }
  lab.importData(data);
  startPath();
  assert.ok(lab.getView().playing);
  for (let t=0;t<100 && lab.getView().playing;t++) lab.autoTick();
  const view = lab.getView(), end = lab.sampleRoute(view.route.length);
  assert.equal(end.z,-15+11/16+h);
  assert.equal(lab.getState().z,end.z);
  assert.equal(lab.getState().vz,0);
  assert.equal(view.playing,false);
});
