import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import {loadLab} from './lab.mjs';
import {footprint} from './geometry.mjs';
import {recordTape,verifyTape} from './replay.mjs';

const read = file => fs.readFileSync(new URL('../'+file,import.meta.url),'utf8');
for (const [name,limit] of [['lookahead',510],['boundary',839],['hairpin',692]]) {
  test('wide ice with full hull support: '+name,t=>{
    const {lab,start,physics} = loadLab(read('index.html'));
    lab.importData(JSON.parse(read(name+'_map.json')));
    start();
    const initial = lab.getState(), states = [];
    while (lab.getView().playing && states.length<limit) {
      const s = lab.autoTick();
      assert.equal(footprint(lab,s.x,s.z).dry,0,'ice lost at tick '+s.tick);
      states.push(s);
    }
    const {route,playing} = lab.getView();
    assert(!playing && states.length && !route.liveSafetyStop);
    assert.equal(route.progress,route.length);
    verifyTape(physics,lab.terrainAt,recordTape(lab.exportData(),initial,[],states.length),states,limit);
    t.diagnostic(JSON.stringify({ticks:states.length,maxError:route.maxError}));
  });
}
