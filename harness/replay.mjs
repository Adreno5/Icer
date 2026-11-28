import assert from 'node:assert/strict';
import {createHash} from 'node:crypto';
import {loadLab} from './lab.mjs';
import {fixture} from './cases.mjs';
export const fields=['tick','x','z','vx','vz','yaw','omega','friction'];
export const letters=['w','a','s','d'];
export const hash=v=>createHash('sha256').update(JSON.stringify(v)).digest('hex');
export function numeric(o,keys,where) {
  for(const k of keys) assert(Number.isFinite(o?.[k]),`${where}.${k} is not finite: ${o?.[k]}`);
}
export function near(a,b,tolerance,where) {
  assert(Number.isFinite(a)&&Number.isFinite(b)&&Math.abs(a-b)<=tolerance,`${where}: ${a} vs ${b} (tolerance ${tolerance})`);
}
export function keyMask(row) {
  let m=0; for(let i=0;i<letters.length;i++){const k=letters[i];assert.equal(typeof row[k],'boolean',`invalid recorded ${k}`);if(row[k])m|=1<<i;} return m;
}
export const keys=m=>Object.fromEntries(letters.map((k,i)=>[k,!!(m&(1<<i))]));
export function stateDigest(states) {
  const h=createHash('sha256'),bytes=Buffer.allocUnsafe(fields.length*8);
  for(const state of states){numeric(state,fields,'digest');fields.forEach((k,i)=>bytes.writeDoubleLE(state[k]===0?0:state[k],i*8));h.update(bytes);}
  return h.digest('hex');
}
export function recordTape(exported,start,injections,ticks) {
  const {sequence,sequenceStart,sequenceStartPhase,subtickResolution}=exported;
  assert.equal(subtickResolution,.2);assert.equal(sequenceStartPhase,0);
  for(const k of fields)assert.equal(sequenceStart[k],start[k],`wrong recording start.${k}`);
  return {format:'icer/wasd-rle-1',start:{...sequenceStart},ticks,rows:Array.from(sequence,r=>[r.units,keyMask(r)]),injections};
}
export function decodeTape(tape,limit=6000) {
  assert.equal(tape?.format,'icer/wasd-rle-1'); numeric(tape.start,fields,'tape.start'); assert.equal(tape.start.tick,0);
  assert(Number.isSafeInteger(tape.ticks)&&tape.ticks>0&&tape.ticks<=limit,'invalid replay tick budget');
  const auto=[]; let units=0;
  for(const [n,mask] of tape.rows){
    assert(Number.isSafeInteger(n)&&n>0&&n%5===0&&units+n<=5*tape.ticks,'invalid serialized subtick rows');
    assert(Number.isInteger(mask)&&mask>=0&&mask<=15,'invalid serialized WASD mask');
    units+=n;for(let i=0;i<n;i+=5)auto.push(mask);
  }
  const forced=new Map(); let last=0;
  for(const [tick,mask] of tape.injections){
    assert(Number.isInteger(tick)&&tick>last&&tick<=tape.ticks&&Number.isInteger(mask)&&mask>=0&&mask<=15,'invalid injected tick/mask');
    last=tick;forced.set(tick,mask);
  }
  assert.equal(auto.length+forced.size,tape.ticks,'recorded and injected ticks do not cover elapsed time');
  const result=[];let ai=0;for(let i=1;i<=tape.ticks;i++)result.push(forced.has(i)?forced.get(i):auto[ai++]);return result;
}
export function verifyTape(physics,terrain,tape,states,limit) {
  const masks=decodeTape(tape,limit);let state=tape.start;
  for(let i=0;i<masks.length;i++){
    state=physics.step(state,keys(masks[i]),terrain);
    for(const k of fields)assert.equal(state[k],states[i][k],`serialized replay diverged at tick ${i+1}.${k}`);
  }
  return masks;
}
// Public persisted replay is open loop: it must work even if autoplay cannot be started.
export function replayCourse({html,name,record,maxTicks}) {
  const {map,injections}=fixture(name);assert.equal(record.fixtureSha256,hash(map),'replay fixture changed');
  const rep=record.replay, tape=rep.tape;assert.equal(rep.tapeSha256,hash(tape),'stored replay tape checksum mismatch');
  assert.equal(tape.ticks,record.ticks);assert.deepEqual(tape.injections,injections.filter(([tick])=>tick<=tape.ticks),'unexpected injected keys');
  const masks=decodeTape(tape,maxTicks);const {lab}=loadLab(html);
  lab.importData({...map,boat:tape.start,sequence:[],trace:[],subtickPhase:0,sequenceStartPhase:0});
  const states=masks.map((mask,i)=>{const state=lab.step(keys(mask));numeric(state,fields,`replay@${i+1}`);assert.equal(state.tick,i+1);return state;});
  const digest=stateDigest(states);assert.equal(digest,rep.trajectorySha256,`persisted trajectory mismatch for ${name}`);
  return {verifiedTicks:states.length,trajectorySha256:digest,tapeSha256:rep.tapeSha256};
}
