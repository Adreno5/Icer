import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import {createHash} from 'node:crypto';
import {names} from './cases.mjs';
import {dir,pinnedBaseline,readJson,outputPath,schema} from './report.mjs';
import {exactTwins,summary} from './gates.mjs';
import {primary} from './cases.mjs';
import {finalPages,inspectInputs,makePending,assess,render,writeBundle,publishMeasured} from './final-report.mjs';
const digest=b=>createHash('sha256').update(b).digest('hex'),base=pinnedBaseline();
const program='const coefficients = [.125, 4];\n';
function shell(js=program,model='const H=1.375/2;',label='root'){
  return `<main>${label}</main>\n<!-- BEGIN INLINE: icer-guidance.js -->\n  <script id="icer-guidance">\n${js}</script>\n  <!-- END INLINE: icer-guidance.js -->\n// BEGIN SHARED: vanilla boat constants (edit the root page)\n${model}\n// END SHARED: vanilla boat constants\n`;
}
function inputs(){return finalPages.map(({id},i)=>Buffer.from(i===1?shell(program,undefined,id).replaceAll('\n','\r\n'):shell(program,undefined,id)));}
const analyze=(pages,sha=digest(pages[0]))=>inspectInputs(Buffer.from(program),pages,sha);
function fakeReports(binding){
  const good=Object.fromEntries(names.map(n=>[n,structuredClone(base.metrics[n])]));
  // Synthetic reporting evidence, never benchmark results. Make the old bend twins identical.
  good.bend_blue_w8_tiles.replay=structuredClone(good.bend_blue_w8.replay);good.bend_blue_w8_tiles.ticks=good.bend_blue_w8.ticks;
  return binding.pages.map(p=>({schema,kind:'benchmark',htmlSha256:p.htmlSha256,baselineHtmlSha256:base.htmlSha256,requested:[...names],
    metrics:structuredClone(good),comparison:Object.fromEntries(names.map(n=>[n,{failures:[],paretoFailures:[]}])),
    pairs:Object.fromEntries(Object.values(exactTwins).map(k=>[k,{exact:{ticksEqual:true,startEqual:true,tapeEqual:true,keysEqual:true,stateShaEqual:true,failures:[]}}])),
    aggregates:{primary:{completeFive:true,actual:summary(good,primary)},selected:{actual:summary(good,names)}},
    passed:true,acceptancePassed:true,paretoPassed:false,strictPareto:false,failures:[],paretoFailures:['synthetic diagnostic']}));
}
test('initialization has no candidate metrics, HTML/guidance hashes or browser pass',()=>{
  const r=makePending(base);assert.equal(r.status,'PENDING');assert.equal(r.passed,null);assert.equal(r.binding,null);
  assert.equal(r.baseline.primaryAggregate.ticks,4123);assert.equal(r.pages.length,3);
  for(const p of r.pages){assert.equal(p.status,'PENDING');assert.equal(p.passed,null);assert.equal(p.cases,null);assert.equal(p.htmlSha256,null);}
  assert.equal(r.crossPage.passed,null);assert.equal(r.browser.passed,null);assert.match(render(r),/PENDING/);
  // A real-browser handoff may be reported, not claimed as a Node measurement or reused on another page.
  const binding=analyze(inputs()),valid=Buffer.from(JSON.stringify({schema:'icer-independent-browser-quarter/v1',provenance:'independent test',command:'python controller_regression.py --headless --case quarter --html PAGE',guidanceSha256:binding.guidanceSha256,
    pages:binding.pages.map(p=>({html:p.html,htmlSha256:p.htmlSha256,passed:true,ticks:39,unsafeReport:0,chordClaimErrors:0}))}));
  const reports=fakeReports(binding),current=assess(base,binding,reports,false,valid);assert.equal(current.browser.status,'EXTERNAL_PASS');assert.equal(current.browser.executedByHarness,false);
  assert.match(render(current),/browser-quarter\.json/);
  const changed=structuredClone(binding);changed.pages[2].htmlSha256='f'.repeat(64);assert.equal(assess(base,changed,reports,false,valid).browser.passed,null);
  const bad=JSON.parse(valid);bad.pages[1].unsafeReport=1;assert.equal(assess(base,binding,reports,false,Buffer.from(JSON.stringify(bad))).browser.status,'EXTERNAL_FAIL');
});
test('a confirmed raw root hash and both shared blocks are mandatory; HTML shells and line endings may differ',()=>{
  const pages=inputs(),b=analyze(pages);assert.equal(b.guidanceSha256,digest(program));assert.equal(b.sourceBytesSha256,b.guidanceSha256);
  const crlf=inspectInputs(Buffer.from(program.replaceAll('\n','\r\n')),pages,digest(pages[0]));assert.notEqual(crlf.sourceBytesSha256,b.sourceBytesSha256);assert.equal(crlf.guidanceSha256,b.guidanceSha256);assert.equal(new Set(b.pages.map(p=>p.htmlSha256)).size,3);
  assert(b.pages.every(p=>p.inlineGuidanceSha256===b.guidanceSha256 && p.physicsSha256===b.rootPhysicsSha256));
  const twins=[pages[0],pages[1],pages[1]];assert.equal(inspectInputs(Buffer.from(program),twins,digest(twins[0]),digest(twins[1])).expectedWebsiteSha256,digest(twins[1]));
  assert.throws(()=>inspectInputs(Buffer.from(program),pages,digest(pages[0]),digest(pages[1])),/website SHA-256/);
  for(const sha of [undefined,'3de901bf','x'.repeat(64),'0'.repeat(64)])assert.throws(()=>inspectInputs(Buffer.from(program),pages,sha),/root SHA-256/);
  for(const broken of [shell('const coefficients = [];\n'),shell(program,'const H=0;'),shell().replace('<!-- END INLINE: icer-guidance.js -->',''),shell()+shell()]){
    const p=inputs();p[2]=Buffer.from(broken);assert.throws(()=>analyze(p),/guidance|physics|marker/i);
  }
});
test('three fresh full suites, exact per-case history and independent browser status; Pareto is diagnostic by default',()=>{
  const binding=analyze(inputs()),reports=fakeReports(binding),r=assess(base,binding,reports);
  assert.equal(r.passed,true);assert.equal(r.crossPage.matchedCases,35);assert.equal(r.browser.passed,null);assert.equal(r.pages[1].paretoPassed,false);
  assert.match(render(r),/algorithm_test_map/);assert.match(render(r),/wide_u_cut/);
  const divergent=structuredClone(reports);divergent[2].metrics.quarter.replay.trajectorySha256='a'.repeat(64);
  const d=assess(base,binding,divergent);assert.equal(d.passed,false);assert.equal(d.crossPage.matchedCases,34);assert.match(JSON.stringify(d.crossPage.failures),/quarter.*stateShaEqual/);
  const keys=structuredClone(reports);keys[1].metrics.straight.replay.tape.rows[0][1]^=1;assert.equal(assess(base,binding,keys).passed,false);
  for(const edit of [r=>{delete r.metrics.bend_blue_w8_tiles;},r=>{delete r.pairs.bend_blue_w8_tiles;},r=>{r.htmlSha256='0'.repeat(64);},r=>{r.aggregates.primary.completeFive=false;},r=>{r.acceptancePassed=r.passed=false;r.failures=['real physical failure'];}]){
    const p=structuredClone(reports);edit(p[0]);assert.equal(assess(base,binding,p).passed,false);
  }
});
test('final paths are reserved; init cannot erase a measured report; the summary names only its own artifacts',t=>{
  assert.throws(()=>outputPath(path.join(dir,'reports','final','lab.json'),[]),/output|reserved/);
  fs.mkdirSync(path.join(dir,'tmp'),{recursive:true});const tmp=fs.mkdtempSync(path.join(dir,'tmp','report-test-'));
  t.after(()=>{for(const f of fs.readdirSync(tmp))fs.unlinkSync(path.join(tmp,f));fs.rmdirSync(tmp);});
  const pending=makePending(base);writeBundle(tmp,pending);writeBundle(tmp,pending);
  assert.deepEqual(fs.readdirSync(tmp).sort(),['REPORT.md','summary.json']);
  const binding=analyze(inputs()),reports=fakeReports(binding);publishMeasured(tmp,base,binding,reports);
  const saved=readJson(path.join(tmp,'summary.json'));for(const p of saved.pages){
    const bytes=fs.readFileSync(path.join(tmp,p.artifact));assert.equal(digest(bytes),p.artifactSha256);const file=JSON.parse(bytes);assert.equal(file.htmlSha256,p.htmlSha256);assert.equal(file.finalBinding.sourceBytesSha256,binding.sourceBytesSha256);
  }
  assert.throws(()=>writeBundle(tmp,pending),/refus|existing|measured/i);assert.equal(readJson(path.join(tmp,'summary.json')).status,'PASS');
});
