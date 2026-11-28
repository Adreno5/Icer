// Rebuild the portable fixtures from the lab's official sources. No JavaScript controller is used
// by the Kotlin replay. Keep original cubic handles; query the actual block material, not stroke metadata.
import fs from 'node:fs';
import { createHash } from 'node:crypto';
import path from 'node:path';
import { pathToFileURL } from 'node:url';
import { parseArgs } from 'node:util';
import { loadWebsite } from './website-vm.mjs';
const {values} = parseArgs({options:{'lab-root':{type:'string'}, help:{type:'boolean'}}});
const labRoot = values['lab-root'] || process.env.ICER_LAB_ROOT;
if (values.help || !labRoot) {
  console.error('Raw-map import only: node harness/export-course-fixtures.mjs --lab-root <IceBoatPhysicsLab> (or set ICER_LAB_ROOT). Build, parity and -Courses use the release fixtures.');
  process.exit(values.help ? 0 : 2);
}
const { fixture, names } = await import(pathToFileURL(path.resolve(labRoot, 'harness', 'cases.mjs')).href);
const dir = new URL('./courses/', import.meta.url);
fs.mkdirSync(dir, { recursive:true });
const html = fs.readFileSync(new URL('../../Website/index.html', import.meta.url), 'utf8');
fs.writeFileSync(new URL('names.txt', dir), names.join('\n')+'\n');
for (const name of names) {
  const {map,injections} = fixture(name), {lab, start} = loadWebsite(html);
  lab.importData(map); start(); const boat = lab.getState();
  const digest = createHash('sha256').update(JSON.stringify(map)).digest('hex');
  const rows = [`# map ${digest}`, `start ${boat.x} ${boat.z} ${boat.yaw}`];
  for (const [tick,mask] of injections) rows.push(`inject ${tick} ${mask}`);
  for (const seg of map.routes) rows.push('cubic '+seg.points.flatMap(p=>[p.x,p.z]).join(' '));
  // Bezier curves stay inside their control hull; include the stroke radius and endpoint caps.
  let x0=Infinity,x1=-Infinity,z0=Infinity,z1=-Infinity;
  function contain(x,z,r) { x0=Math.min(x0,Math.floor(x-r)); x1=Math.max(x1,Math.ceil(x+r));
    z0=Math.min(z0,Math.floor(z-r)); z1=Math.max(z1,Math.ceil(z+r)); }
  for(const t of map.tiles) contain(t.x,t.z,1);
  for(const c of map.curves) for(const p of c.points) contain(p.x,p.z,c.width/2+1);
  for(let z=z0;z<=z1;z++) {
    let prev='ground', from=x0;
    for(let x=x0;x<=x1+1;x++) {
      const now=x>x1?'ground':lab.terrainAt(x,z);
      if(now!==prev) { if(prev!=='ground') rows.push(`row ${z} ${from} ${x-1} ${prev}`); from=x; prev=now; }
    }
  }
  fs.writeFileSync(new URL(name+'.track',dir),rows.join('\n')+'\n');
  console.log(`${name}: ${rows.length} records`);
}
