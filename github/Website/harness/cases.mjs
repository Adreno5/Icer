import assert from 'node:assert/strict';
import fs from 'node:fs';
import {fileURLToPath} from 'node:url';
const read = path => JSON.parse(fs.readFileSync(new URL(path,import.meta.url),'utf8'));
export const root = fileURLToPath(new URL('../',import.meta.url));
export const primary = ['algorithm_test_map','boundary_map','hairpin_map','lookahead_map','oscillation_map'];
const legacySpec = read('./data/legacy.json');
export const oldRegression = Object.keys(legacySpec);
const legacy = [...oldRegression,'narrow_straight_blue','narrow_straight_packed'];
const generatedSpec = {
  straight_blue_w6: {shape:'straight',width:6},
  straight_blue_w6_tiles: {shape:'straight',width:6,tiles:true,pair:'straight_blue_w6'},
  bend_blue_w8: {}, bend_blue_w8_tiles: {tiles:true,pair:'bend_blue_w8'},
  bend_mirror: {sx:-1,pair:'bend_blue_w8'}, bend_translate: {dx:37,dz:-53,pair:'bend_blue_w8'},
  bend_tiles_mirror_translate: {tiles:true,sx:-1,dx:-79,dz:41,pair:'bend_blue_w8_tiles'},
  bend_blue_w3: {width:3}, bend_blue_w16: {width:16},
  bend_ice_w3: {material:'ice',width:3}, bend_ice_w8: {material:'ice'}, bend_ice_w16: {material:'ice',width:16},
  bend_packed_w3: {material:'packed',width:3}, bend_packed_w8: {material:'packed'}, bend_packed_w16: {material:'packed',width:16},
  bend_mixed: {mixed:true}, bend_kick_left: {sign:-1}, bend_kick_right: {sign:1},
};
export const groups = {primary,legacy,generated:Object.keys(generatedSpec),equivalence:['straight_blue_w6_tiles','bend_blue_w8_tiles'],
  transforms:['bend_mirror','bend_translate','bend_tiles_mirror_translate'],disturbance:['bend_mixed','bend_kick_left','bend_kick_right']};
export const names = [...primary,...legacy,...groups.generated];
export const counterpart = n => generatedSpec[n]?.pair;
export const pose = n => ({sx:generatedSpec[n]?.sx??1,dx:generatedSpec[n]?.dx??0,dz:generatedSpec[n]?.dz??0});
const point = ([x,z]) => ({x,z});
const routes = curves => curves.map(ps=>({points:ps.map(point)}));
function empty(rs) {
  return {version:3,subtickResolution:.2,subtickPhase:0,sequenceStartPhase:0,tiles:[],curves:[],routes:rs,spawn:{...rs[0].points[0],yaw:0},sequence:[]};
}
function strokes(rs,width,type) { return structuredClone(rs).map(r=>({...r,width,type})); }
function legacyMap(name) {
  const narrow = name.startsWith('narrow_straight_');
  const spec=legacySpec[narrow?'long_straight':name],map=empty(routes(spec.routes));
  if(spec.box){const [x0,x1,z0,z1]=spec.box;for(let x=x0;x<=x1;x++)for(let z=z0;z<=z1;z++)map.tiles.push({x,z,type:'blue'});}
  else {map.curves=strokes(map.routes,narrow?3:spec.width,narrow?name.split('_').at(-1):'blue'); if(narrow)map.curves[0].points[3].x+=10;}
  return map;
}
const straight=[[[0,0],[0,32],[0,64],[0,96]]];
const bend=[[[0,0],[0,14],[0,28],[0,42]],[[0,42],[0,54],[10,64],[22,64]],[[22,64],[34,64],[46,64],[58,64]]];
const entry=[[0,-12],[0,-8],[0,-4],[0,0]];
const exit={straight:[[0,96],[0,100],[0,104],[0,108]],bend:[[58,64],[62,64],[66,64],[70,64]]};
// Includes the Bezier control hull, endpoint caps, and a dry guard band.
export const bounds={straight:[-11,11,-24,120],bend:[-12,82,-24,78]};
export function shapeOf(name) {return generatedSpec[name]?.shape??'bend';}
export function canonical(shape,width,type) {
  const raw=shape==='straight'?straight:bend, map=empty(routes(raw));
  map.curves=strokes(routes([entry,...raw,exit[shape]]),width,type);return map;
}
export function transform(map,{sx,dx,dz}) {
  const p=({x,z})=>({x:sx*x+dx,z:z+dz});
  return {...map, routes:map.routes.map(r=>({...r,points:r.points.map(p)})),curves:map.curves.map(r=>({...r,points:r.points.map(p)})),
    // A reflected unit cell [x,x+1) has lower corner -x-1, not -x.
    tiles:map.tiles.map(t=>({...t,x:sx===1?t.x+dx:dx-t.x-1,z:t.z+dz})),spawn:{...p(map.spawn),yaw:map.spawn.yaw*sx}};
}
function kicks(sign) {
  if(!sign)return [];
  // One short steering pulse on entry and one counter-pulse in the bend. Tick
  // numbers are absolute physical steps, not wall time or callback counts.
  return [[24,sign<0?3:9],[25,sign<0?3:9],[26,sign<0?3:9],[53,sign<0?8:2],[54,sign<0?8:2]];
}
export function fixture(name) {
  if(primary.includes(name))return {map:read(`../${name}.json`),injections:[]};
  if(legacy.includes(name))return {map:legacyMap(name),injections:[]};
  assert(Object.hasOwn(generatedSpec,name),`unknown case: ${name}`);
  const spec=generatedSpec[name],shape=shapeOf(name),map=canonical(shape,spec.width??8,spec.material??'blue');
  if(spec.tiles){map.curves=[];for(const [z,x0,x1] of read('./data/raster.json')[shape])for(let x=x0;x<=x1;x++)map.tiles.push({x,z,type:'blue'});}
  if(spec.mixed) {
    // Two inset bands replace real blue cells on the straight and at turn-in.
    for(const [z0,z1,type] of [[13,22,'packed'],[35,43,'ice']])for(let z=z0;z<=z1;z++)for(let x=-3;x<=2;x++)map.tiles.push({x,z,type});
  }
  return {map:transform(map,pose(name)),injections:kicks(spec.sign)};
}
