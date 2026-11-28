// Run the sibling production autoplay from cold spawn. Never feed the JS actions to Kotlin.
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import {pathToFileURL} from 'node:url';
import {createHash} from 'node:crypto';
import {loadWebsite} from './website-vm.mjs';
const courseFile = name => fs.readFileSync(new URL('./courses/'+name,import.meta.url),'utf8').trim().split(/\r?\n/);
const names = courseFile('names.txt');
function fixture(name) {
  const map = {version:3, subtickResolution:.2, subtickPhase:0, sequenceStartPhase:0, tiles:[], curves:[], routes:[], sequence:[]};
  const injections = [];
  for (const line of courseFile(name+'.track')) {
    const [tag,...args] = line.split(' '), n = args.map(Number);
    switch (tag) {
      case '#': break;
      case 'start': map.spawn = {x:n[0],z:n[1],yaw:n[2]}; break;
      case 'cubic': map.routes.push({points:[0,2,4,6].map(i=>({x:n[i], z:n[i+1]}))}); break;
      case 'row': for(let x=n[1];x<=n[2];x++) map.tiles.push({x,z:n[0],type:args[3]}); break;
      case 'inject': injections.push(n); break;
      default: throw Error('unknown track record: '+tag);
    }
  }
  return {map, injections};
}
const letters = ['w','a','s','d'];
const keys = mask => Object.fromEntries(letters.map((k,i)=>[k,!!(mask&(1<<i))]));
function keyTape(record,initial,forced,ticks) {
  assert.equal(record.sequenceStartPhase,0); assert.equal(record.subtickResolution,.2);
  for(const k of ['tick','x','z','yaw','omega','vx','vz']) assert.equal(record.sequenceStart[k],initial[k]);
  const automatic=[];
  for(const row of record.sequence) {
    assert(Number.isSafeInteger(row.units) && row.units>0 && row.units%5===0);
    const mask = letters.reduce((m,k,i)=>{assert.equal(typeof row[k], 'boolean'); return m | (row[k]?1<<i:0);},0);
    for(let i=0;i<row.units;i+=5) automatic.push(mask);
  }
  assert.equal(automatic.length+forced.size,ticks);
  let i=0; return Buffer.from(Array.from({length:ticks},(_,t)=>forced.get(t+1) ?? automatic[i++]));
}
const read=name=>fs.readFileSync(new URL('../../Website/'+name,import.meta.url),'utf8');
export function courseRows() {
  const rows=[];
  const html=read('index.html'), source=read('icer-guidance.js');
  assert.equal(/<script id="icer-guidance">([\s\S]*?)<\/script>/.exec(html)[1].trim().replaceAll('\r\n','\n'),source.trim().replaceAll('\r\n','\n'));
  rows.push('# JS SHA256 '+createHash('sha256').update(source).digest('hex'));
  rows.push('case,ticks,max,rms,peak,entry,hullOff,keyDigest,firstUnsafeArc');
  for(const name of names) {
    const {map,injections}=fixture(name), {lab,start}=loadWebsite(html); lab.importData(map); start();
    let v=lab.getView(), boat=lab.getState(), t=0, sum=0, max=0, peak=0, hullOff=0, entry='', travel=0;
    const initial=boat, forced=new Map(injections); assert.equal(boat.tick,0); const length=v.route.length, end=lab.sampleRoute(length);
    let firstUnsafeArc='', prev=lab.sampleRoute(0);
    for (let i=1;i<=Math.ceil(length/.25);i++) {
      const s=Math.min(length,i*.25), p=lab.sampleRoute(s);
      if(!lab.safeChord(prev,p)) {firstUnsafeArc=s;break;} prev=p;
    }
    // Entry metrics only for fixtures with a defined straight-to-bend station.
    const join = name==='fast_entry'?500:name==='tight_fast_entry'?200:Infinity;
    while(v.playing && t<6000) {
      const old=boat, mask=forced.get(t+1); boat=mask===undefined ? lab.autoTick() : lab.step(keys(mask)); v=lab.getView(); t++; assert.equal(boat.tick,t);
      const p=v.route.projection, e=Math.abs(-(boat.x-p.x)*p.tz+(boat.z-p.z)*p.tx), speed=Math.hypot(boat.vx,boat.vz);
      max=Math.max(max,e); sum+=e*e; peak=Math.max(peak,speed); travel+=Math.hypot(boat.x-old.x,boat.z-old.z);
      if(entry==='' && p.s>=join) entry=speed;
      if(!lab.hullOnIce(boat.x,boat.z)) hullOff++;
    }
    const dx=boat.x-end.x,dz=boat.z-end.z,speed=Math.hypot(boat.vx,boat.vz);
    assert(!v.playing && v.route.progress>=length-.01 && dx*end.tx+dz*end.tz>=0 && travel>=.85*length && Math.hypot(dx,dz)<=Math.max(2,3*speed),name);
    const digest=createHash('sha256').update(keyTape(lab.exportData(),initial,forced,t)).digest('hex');
    rows.push([name,t,max,Math.sqrt(sum/t),peak,entry,hullOff,digest,firstUnsafeArc].join(','));
  }
  return rows;
}
if (process.argv[1] && pathToFileURL(path.resolve(process.argv[1])).href === import.meta.url) console.log(courseRows().join('\n'));
