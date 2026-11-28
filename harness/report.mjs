import fs from 'node:fs';
import path from 'node:path';
import assert from 'node:assert/strict';
import {randomUUID} from 'node:crypto';
import {fileURLToPath} from 'node:url';
import {names,primary} from './cases.mjs';
import {hash} from './replay.mjs';
export const dir=fileURLToPath(new URL('./',import.meta.url));
export const originalPath=path.join(dir,'baselines','original.json');
export const schema='icer-data-harness/v2';
export const baselineDigest='03351bb04b400f6adc5fa30355e5309771446e7b5015efc1c669e01cecc52153';
export const readJson=p=>JSON.parse(fs.readFileSync(p,'utf8').replace(/^\uFEFF/,''));
export function pinnedBaseline(){
  const b=readJson(originalPath);assert.equal(hash(b),baselineDigest,'sealed original baseline changed');
  assert.deepEqual(Object.keys(b.metrics),names,'suite coverage changed');return b;
}
function leaves(obj,prefix='',out={}){
  for(const [k,v] of Object.entries(obj??{})){
    const name=prefix?`${prefix}.${k}`:k;
    if(['replay.tape','wallMs','error'].includes(name))continue; // tape payload is independently checksummed
    if(typeof v==='number' || typeof v==='boolean' || (typeof v==='string' && name.endsWith('Sha256')) || v===null)out[name]=v;
    else if(typeof v==='object' && !Array.isArray(v))leaves(v,name,out);
  }return out;
}
const gates={ticks:'<=',seconds:'<=',length:'=',progressPerTick:'>=',rmsCrossTrack:'<=',maxCrossTrack:'<=',offIceTicks:'<=',
  fullyOffIceTicks:'<=',offIceWithSafeRouteCenter:'<=',centerGroundTicks:'<=',finished:'finish',timedOut:'no timeout'};
export function detail(candidate,baseline,scope=''){
  const main=primary.includes(scope)||scope==='primary-aggregate';
  const a=leaves(candidate),b=leaves(baseline),out={};
  for(const k of new Set([...Object.keys(b),...Object.keys(a)])){
    const actual=a[k]??null,base=b[k]??null,n=typeof actual==='number' && Number.isFinite(actual) && typeof base==='number' && Number.isFinite(base);
    out[k]={baseline:base,actual,delta:n?actual-base:null,percent:n&&base!==0?(actual-base)/Math.abs(base)*100:null,
      role:['apexZ','maxSRun','historicalEntryExcess'].includes(k)?'historical only':['steadyTurnSpeed','steadyTurnRatio'].includes(k)?'steady reference only':
        ['unsafeReport','chordClaimErrors','retreatClaimErrors','unsafeDisplay','displayClaimErrors'].includes(k)?'must be zero':main && ['ticks','rmsCrossTrack'].includes(k)?'strictly lower':
        ['offIceTicks','fullyOffIceTicks','centerGroundTicks','offIceWithSafeRouteCenter','length','finished','timedOut'].includes(k)?gates[k]:
        ['ticks','seconds','progressPerTick','rmsCrossTrack','maxCrossTrack'].includes(k)?'Pareto / see case gates':'observed'};
  }return out;
}
export function aggregateFailures(a,b){
  const fail=[];if(a.finished!==a.cases || a.measured!==a.cases)fail.push('missing or unfinished aggregate cases');
  for(const [k,d] of [['ticks',-1],['seconds',-1],['progressPerTick',1],['rmsCrossTrack',-1],['maxCrossTrack',-1],['offIceTicks',-1],['fullyOffIceTicks',-1]]){
    const av=a[k],bv=b[k];if(!Number.isFinite(av)||!Number.isFinite(bv))fail.push(`${k}: missing/nonfinite aggregate`);
    else if((bv-av)*d>(Number.isInteger(bv)&&['ticks','offIceTicks','fullyOffIceTicks'].includes(k)?0:1e-9*Math.max(1,Math.abs(bv))))fail.push(`${k}: ${bv} -> ${av}`);
  }return fail;
}
export function printDetail(label,rows){
  const fmt=x=>typeof x==='number'?(Number.isInteger(x)?String(x):Number(x.toPrecision(9)).toString()):x===null?'n/a':String(x);
  console.log(`\n[${label}] metric | baseline | candidate | delta | delta% | role`);
  for(const [k,r] of Object.entries(rows))console.log(`  ${k} | ${fmt(r.baseline)} | ${fmt(r.actual)} | ${fmt(r.delta)} | ${fmt(r.percent)} | ${r.role}`);
}
const inside=(base,p)=>{const rel=path.relative(base,p);return !!rel && !rel.startsWith('..'+path.sep)&&rel!=='..'&&!path.isAbsolute(rel);};
export function outputPath(value,inputs){
  if(!value)return null;const out=path.resolve(value),h=path.resolve(dir),rel=path.relative(h,out).replaceAll('\\','/').toLowerCase();
  assert(inside(h,out) && out.toLowerCase().endsWith('.json') && !/^(?:baselines\/|data\/|reports\/final\/|tmp\/original-)/.test(rel),'--output must be a writable JSON report under harness, not a fixture, snapshot or reserved final report');
  assert(!inputs.some(p=>p && path.relative(out,path.resolve(p))===''),'--output would overwrite an input');
  let existing=path.dirname(out);while(!fs.existsSync(existing))existing=path.dirname(existing);
  const real=fs.realpathSync(existing),root=fs.realpathSync(h);
  assert(path.relative(root,real)==='' || inside(root,real),'output parent resolves outside harness');
  assert(!fs.existsSync(out) || !fs.lstatSync(out).isSymbolicLink(),'refusing a symlink output');
  // Also protect immutable directories if reached via a junction or symlink alias.
  const resolved=path.join(real,path.relative(existing,out)),target=path.relative(root,resolved).replaceAll('\\','/').toLowerCase();
  assert(!/^(?:baselines\/|data\/|reports\/final\/|tmp\/original-)/.test(target),'resolved output is immutable');return out;
}
export function save(out,report){
  if(!out)return;
  fs.mkdirSync(path.dirname(out),{recursive:true});const temporary=out+'.'+randomUUID()+'.tmp';
  // Keep potentially thousands of [subtick units, WASD mask] pairs compact.
  const text=JSON.stringify(report,null,2).replace(/("rows": |"injections": )(\[\s*\[\s*\d+\s*,[\s\S]*?\n\s*\]\s*\])/g,(_,k,v)=>k+JSON.stringify(JSON.parse(v)));
  fs.writeFileSync(temporary,text+'\n',{flag:'wx'});fs.renameSync(temporary,out);
}
