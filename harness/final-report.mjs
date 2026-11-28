// Final evidence is generated from three frozen pages, never from a candidate JSON.
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import {createHash} from 'node:crypto';
import {parseArgs} from 'node:util';
import {pathToFileURL} from 'node:url';
import {names,primary,root} from './cases.mjs';
import {benchmark} from './icer-harness.mjs';
import {compareRecordings,exactTwins,summary} from './gates.mjs';
import {dir,baselineDigest,pinnedBaseline,readJson,save,schema} from './report.mjs';

export const finalPages=[{id:'lab',html:'index.html'},{id:'website',html:'github/Website/index.html'},
  {id:'mod-website',html:'github/Minecraft Mod/Website/index.html'}];
const source='github/Minecraft Mod/Website/icer-guidance.js', finalDir=path.join(dir,'reports','final');
const receiptPath='harness/data/browser-quarter.json';
const quarterCommand='python controller_regression.py --headless --case quarter --html PAGE';
const core=['<!-- BEGIN INLINE: icer-guidance.js -->','<!-- END INLINE: icer-guidance.js -->'];
const model=['// BEGIN SHARED: vanilla boat constants (edit the root page)','// END SHARED: vanilla boat constants'];
const sha=b=>createHash('sha256').update(b).digest('hex');
const normalized=b=>new TextDecoder('utf-8',{fatal:true,ignoreBOM:true}).decode(b).replace(/\r\n?/g,'\n');
const validSha=s=>typeof s==='string' && /^[0-9a-f]{64}$/i.test(s);
function block(text,[start,end],id){
  const a=text.indexOf(start),b=text.indexOf(end);assert(a>=0 && b>a && a===text.lastIndexOf(start) && b===text.lastIndexOf(end),`${id}: missing, duplicated or unordered marker ${start}`);
  return text.slice(a+start.length,b);
}
export function inspectInputs(sourceBytes,pageBytes,expected,expectedSite=null){
  assert(validSha(expected),'supply the confirmed full root SHA-256');assert.equal(pageBytes.length,finalPages.length);
  assert.equal(sha(pageBytes[0]),expected.toLowerCase(),'root SHA-256 differs from the confirmed page; not running');
  const js=normalized(sourceBytes);assert(js.trim() && !/<\/script/i.test(js) && ![...core,...model].some(m=>js.includes(m)),'invalid canonical guidance');
  const guidanceSha256=sha(js);
  const pages=finalPages.map((p,i)=>{
    const text=normalized(pageBytes[i]),inline=block(text,core,p.id).match(/^\s*<script id="icer-guidance">\n([\s\S]*?)<\/script>\s*$/);
    assert(inline && sha(inline[1])===guidanceSha256,`${p.id}: inline guidance/weights differ from canonical source`);
    const constants=block(text,model,p.id);assert(constants.trim(),`${p.id}: empty physics block`);
    return {...p,htmlSha256:sha(pageBytes[i]),inlineGuidanceSha256:sha(inline[1]),physicsSha256:sha(constants)};
  });
  if(expectedSite!==null){
    assert(validSha(expectedSite),'supply the confirmed full website SHA-256');
    for(const p of pages.slice(1))assert.equal(p.htmlSha256,expectedSite.toLowerCase(),`${p.id}: website SHA-256 differs from confirmed release`);
  }
  const rootPhysicsSha256=pages[0].physicsSha256;
  for(const p of pages)assert.equal(p.physicsSha256,rootPhysicsSha256,`${p.id}: physics constants differ from the root page`);
  return {expectedRootSha256:expected.toLowerCase(),expectedWebsiteSha256:expectedSite?.toLowerCase()??null,source,sourceBytesSha256:sha(sourceBytes),guidanceSha256,rootPhysicsSha256,pages};
}
const columns=['ticks','seconds','progressPerTick','rmsCrossTrack','maxCrossTrack','offIceTicks','fullyOffIceTicks'];
const compact=m=>Object.fromEntries(columns.map(k=>[k,Number.isFinite(m?.[k])?m[k]:null]));
const pending=()=>({status:'PENDING',passed:null});
const state=ok=>ok?'PASS':'FAIL';
export function makePending(base){
  return {schema:'icer-final-data/v1',scope:'three-page headless physics and controller; browser RAF is separate',...pending(),
    runAt:null,strictPareto:false,guidanceSource:source,binding:null,
    baseline:{file:'harness/baselines/original.json',semanticSha256:baselineDigest,htmlSha256:base.htmlSha256,caseCount:names.length,totalTicks:base.ticks,allAggregate:compact(summary(base.metrics,names)),
      cases:Object.fromEntries(names.map(n=>[n,compact(base.metrics[n])])),primaryAggregate:compact(summary(base.metrics,primary))},
    pages:finalPages.map(p=>({...p,...pending(),acceptancePassed:null,paretoPassed:null,htmlSha256:null,artifact:null,artifactSha256:null,
      measured:null,finished:null,accepted:null,primaryAggregate:null,allAggregate:null,audit:null,cases:null,failures:[],paretoFindings:null})),
    crossPage:{...pending(),expectedCases:names.length,matchedCases:null,failures:[]},
    browser:{status:'OUTSIDE_DATA_SCOPE',passed:null,executedByHarness:false,command:quarterCommand,evidence:null}};
}
const complete=list=>Array.isArray(list) && list.length===names.length && names.every(n=>list.includes(n));
function pageResult(p,r,b,base,strict){
  const issues=[],check=(yes,msg)=>{if(!yes)issues.push(msg);};
  check(r?.schema===schema && r.kind==='benchmark','not a benchmark');
  check(r?.htmlSha256===b.htmlSha256 && r?.baselineHtmlSha256===base.htmlSha256,'wrong HTML or baseline fingerprint');
  check(complete(r?.requested) && complete(Object.keys(r?.metrics??{})),'incomplete case coverage');
  check(r?.aggregates?.primary?.completeFive===true,'missing five-primary aggregate');
  check(r?.strictPareto===strict,'unexpected Pareto mode');
  const all=r?.aggregates?.selected?.actual;
  check(all?.cases===names.length && all?.finished===names.length && all?.measured===names.length,'incomplete measured/finished aggregate');
  for(const [reference,tile] of Object.entries(exactTwins)){
    const e=r?.pairs?.[tile]?.exact;
    check(e?.failures?.length===0 && ['ticksEqual','startEqual','tapeEqual','keysEqual','stateShaEqual'].every(k=>e[k]===true),`exact invariant: ${reference} / ${tile}`);
  }
  const cases=Object.fromEntries(names.map(n=>{
    const m=r?.metrics?.[n],c=r?.comparison?.[n];
    const usable=m?.finished===true && !m.timedOut && m.fixtureSha256===base.metrics[n].fixtureSha256 && columns.every(k=>Number.isFinite(m[k])) &&
      m.replay?.deterministicRepeat===true && m.replay.verifiedTicks===m.ticks;
    check(usable,`${n}: missing, incomplete or nonfinite trajectory`);
    const ok=usable && c?.failures?.length===0;check(ok,`${n}: case acceptance failed`);
    return [n,{...compact(m),passed:ok,finished:m?.finished===true,paretoFindings:c?.paretoFailures?.length??null}];
  }));
  if(Array.isArray(r?.failures))issues.push(...r.failures);else issues.push(r?.error??'missing acceptance verdict');
  check(r?.acceptancePassed===true,'default acceptance failed');
  const acceptancePassed=!issues.length,paretoPassed=r?.paretoPassed===true;
  if(strict && !paretoPassed)issues.push('strict Pareto failed');check(r?.passed===true,'benchmark did not pass in requested mode');
  return {...p,htmlSha256:b.htmlSha256,status:state(!issues.length),passed:!issues.length,acceptancePassed,paretoPassed,
    measured:all?.measured??0,finished:all?.finished??0,accepted:Object.values(cases).filter(v=>v.passed).length,
    primaryAggregate:compact(r?.aggregates?.primary?.actual),allAggregate:compact(all),audit:Object.fromEntries(
      ['unsafeReport','unsafeDisplay','chordClaimErrors','displayClaimErrors','retreatClaimErrors','retreatsOldUnsafe','unsupportedOrigins','noSafeFoot'].map(k=>{
        const counts=names.map(n=>r?.metrics?.[n]?.targetAudit?.[k]);return [k,counts.every(Number.isSafeInteger)?counts.reduce((sum,x)=>sum+x,0):null];
      })),cases,failures:issues,paretoFindings:r?.paretoFailures?.length??null};
}
// A handoff from the independent browser run is never a Node measurement.
// Credit it only for the *same physical pages*, not just the same driving formulas.
function externalQuarter(binding,bytes){
  const other={status:'OUTSIDE_DATA_SCOPE',passed:null,executedByHarness:false,command:quarterCommand,evidence:null};
  if(!bytes)return other;
  const e=JSON.parse(normalized(bytes));assert(e.schema==='icer-independent-browser-quarter/v1' && e.command===quarterCommand &&
    typeof e.provenance==='string' && e.provenance.length && Array.isArray(e.pages),'invalid independent browser receipt');
  if(e.guidanceSha256!==binding.guidanceSha256 || e.pages.length!==finalPages.length || !binding.pages.every(p=>e.pages.some(row=>row.html===p.html && row.htmlSha256===p.htmlSha256)))
    return {...other,note:'The available independent quarter run is for different HTML fingerprints.'};
  for(const p of e.pages)assert(typeof p.passed==='boolean' && ['ticks','unsafeReport','chordClaimErrors'].every(k=>Number.isSafeInteger(p[k]) && p[k]>=0),'incomplete browser receipt');
  const passed=e.pages.every(p=>p.passed && p.ticks>0 && !p.unsafeReport && !p.chordClaimErrors);
  return {...other,status:passed?'EXTERNAL_PASS':'EXTERNAL_FAIL',passed,evidence:receiptPath,evidenceSha256:sha(bytes),provenance:e.provenance,pages:e.pages};
}
export function assess(base,binding,reports,strict=false,receipt=null){
  const doc=makePending(base);doc.runAt=new Date().toISOString();doc.strictPareto=strict;doc.binding=binding;doc.browser=externalQuarter(binding,receipt);
  doc.pages=doc.pages.map((p,i)=>pageResult(p,reports[i],binding.pages[i],base,strict));
  const failures=[];let matchedCases=0;
  for(const n of names){
    const left=reports[0]?.metrics?.[n];let matched=true;
    for(let i=1;i<finalPages.length;i++){
      const right=reports[i]?.metrics?.[n],pair=compareRecordings(left,right);
      if(!left?.fixtureSha256 || left.fixtureSha256!==right?.fixtureSha256)pair.failures.push('different fixture');
      if(pair.failures.length){matched=false;failures.push({case:n,against:finalPages[i].id,firstDifferentKeyTick:pair.firstDifferentKeyTick,failures:pair.failures});}
    }
    if(matched)matchedCases++;
  }
  doc.crossPage={status:state(!failures.length),passed:!failures.length,expectedCases:names.length,matchedCases,failures};
  doc.passed=doc.pages.every(p=>p.passed) && doc.crossPage.passed;doc.status=state(doc.passed);return doc;
}
const fmt=x=>Number.isFinite(x)?Number(x.toFixed(5)).toString():'—';
const delta=(a,b)=>!Number.isFinite(a) || !Number.isFinite(b)?'—':`${fmt(a)} (${a-b>0?'+':''}${fmt(a-b)})`;
export function render(r){
  const browserLabel={OUTSIDE_DATA_SCOPE:'本数据包不代签',EXTERNAL_PASS:'独立浏览器通过',EXTERNAL_FAIL:'独立浏览器未通过'}[r.browser.status]??r.browser.status;
  const b=r.baseline,lines=['# Icer 三页最终对照（纯数据）','',`**三页数据：${r.status}**　同案例轨迹一致性：${r.crossPage.status}　浏览器 quarter 动画：${browserLabel}`,'',
    r.status==='PENDING'?'等待确认同步后的根 HTML SHA-256。尚未测量三页；没有候选成绩。':`测量时间（UTC）：${r.runAt}。Pareto ${r.strictPareto?'参与退出判定':'只作诊断'}。`,
    '',`原版快照 SHA-256：\`${b.htmlSha256}\`；[唯一原版基线](../../baselines/original.json) · [机器清单](summary.json) · [Harness 用法](../../README.md) · [交付文件](../../FILES.md)。`,
    `共享权重/控制器来源：\`${r.guidanceSource}\`。三页 HTML 各验原始字节；内联核心与物理常量仅归一换行后比较。`,'',
    '| 页面 | 纯数据 | 默认验收（图） | 完赛 | Pareto | HTML SHA-256 |','|---|---|---:|---:|---|---|'];
  for(const p of r.pages)lines.push(`| ${p.html} | ${p.status} | ${p.accepted===null?'—':p.accepted+'/'+names.length} | ${p.finished===null?'—':p.finished+'/'+names.length} | ${p.paretoPassed===null?'—':state(p.paretoPassed)} | ${p.htmlSha256??'—'} |`);
  lines.push('','## 原版：五主图','', '| 地图 | tick | 模拟秒 | 净进度/ tick | RMS 横偏 | 峰值横偏 | 船底不全在冰 tick | 船底全干 tick |','|---|---:|---:|---:|---:|---:|---:|---:|');
  for(const [n,m] of [...primary.map(n=>[n,b.cases[n]]),['五图合计 / 加权',b.primaryAggregate]])lines.push(`| ${n} | ${columns.map(k=>fmt(m[k])).join(' | ')} |`);
  lines.push('', '默认验收：五主图每张更快、RMS 更低、离冰不增加，再看按 tick 加权的汇总。其余图看完赛、安全、实际按键物理；满 W 直线可持平。宽 U 贴线与整船安全是硬门槛；旧 apex、S 连按和 1.8 入弯偏好不是。',
    '', '两对同坐标 tiles/stroke：初态、导出 tape、逐 tick WASD、完整状态流 SHA 全等。镜像与平移对照按栅格接触、浮点和查表误差核验，不以历史字节串作为门槛。');
  if(r.binding){
    lines.push('',`源 JS 原始字节 SHA-256：\`${r.binding.sourceBytesSha256}\`。`,
      `共享 guidance SHA-256（LF）：\`${r.binding.guidanceSha256}\`；物理常量 SHA-256（LF）：\`${r.binding.rootPhysicsSha256}\`。`,
      `三页逐图同初态、同键、同状态：${r.crossPage.matchedCases}/${r.crossPage.expectedCases}。`,
      '', '## 成绩与安全汇总', '', '| 页面 / 范围 | tick (Δ) | 秒 (Δ) | 进度/tick (Δ) | RMS (Δ) | 峰值 (Δ) | 船底不全在冰 (Δ) | 全干 (Δ) |', '|---|---:|---:|---:|---:|---:|---:|---:|');
    for(const p of r.pages)for(const [label,actual,ref] of [['五主图',p.primaryAggregate,b.primaryAggregate],['全 35 图',p.allAggregate,b.allAggregate]])
      lines.push(`| ${p.id} / ${label} | ${columns.map(k=>delta(actual[k],ref[k])).join(' | ')} |`);
    lines.push('', '| 页面（全 35 图） | 可安全替代却选危险 p | 可安全替代却显示危险点 | 目的地 / 显示 / 回缩声明错误 | 旧弦不安全时回缩 | 决策起点已不全在冰 / 无安全垂足 |', '|---|---:|---:|---:|---:|---:|');
    for(const p of r.pages){const a=p.audit;lines.push(`| ${p.id} | ${fmt(a.unsafeReport)} | ${fmt(a.unsafeDisplay)} | ${fmt(a.chordClaimErrors)} / ${fmt(a.displayClaimErrors)} / ${fmt(a.retreatClaimErrors)} | ${fmt(a.retreatsOldUnsafe)} | ${fmt(a.unsupportedOrigins)} / ${fmt(a.noSafeFoot)} |`);}
    lines.push('', '下表为实测值（相对原版的有符号差值），单位为模拟 tick、秒、格/ tick 和格。横偏和船底安全分项不得用平均值掩盖。');
    for(const p of r.pages){
      lines.push('',`## ${p.html}`, '',`默认验收：${state(p.acceptancePassed)}；Pareto：${state(p.paretoPassed)}（${p.paretoFindings??'未知'} 项）。完整指标、差值、按键和失败证据：[${p.id}.json](${p.id}.json)。`, '',
        '| 地图 | 默认 | tick (Δ) | 秒 (Δ) | 进度/ tick (Δ) | RMS (Δ) | 峰值 (Δ) | 船底不全在冰 (Δ) | 全干 (Δ) |','|---|---|---:|---:|---:|---:|---:|---:|---:|');
      for(const n of names){const a=p.cases[n];lines.push(`| ${n} | ${state(a.passed)} | ${columns.map(k=>delta(a[k],b.cases[n][k])).join(' | ')} |`);}
      lines.push(`| 五图合计 / 加权 | — | ${columns.map(k=>delta(p.primaryAggregate[k],b.primaryAggregate[k])).join(' | ')} |`);
      if(p.failures.length)lines.push('','默认或所选模式的失败：',...p.failures.map(x=>`- ${x}`));
    }
    if(r.crossPage.failures.length)lines.push('','跨页不一致：',...r.crossPage.failures.map(f=>`- ${f.case} / ${f.against}: ${f.failures.join('; ')}${f.firstDifferentKeyTick?'，首个不同按键 tick '+f.firstDifferentKeyTick:''}`));
  }
  lines.push('','## 浏览器验收（不由本数据报告代签）','',
    '`p` 是已决定的可视目的地；`displayP` 是本帧点，可以安全滞后。Node 检查有限性、弧长和整船扫掠；浏览器单测另证实固定物理 tick 内出现安全的前进动画中间帧，且不改船或决策。',
    '', r.browser.evidence?`[独立浏览器实测回执](../../data/browser-quarter.json)。${r.browser.provenance} 已核对三页完整 HTML SHA-256。`:'本数据包不代签。没有与本轮三页指纹匹配的独立浏览器回执。');
  if(r.browser.evidence){
    lines.push('','| 独立实测页面 | 结果 | tick | unsafeReport | chordClaimErrors |','|---|---|---:|---:|---:|');
    for(const p of r.browser.pages)lines.push(`| ${p.html} | ${state(p.passed && p.ticks>0 && !p.unsafeReport && !p.chordClaimErrors)} | ${p.ticks} | ${p.unsafeReport} | ${p.chordClaimErrors} |`);
  }
  lines.push('', '在工作区根目录重跑独立浏览器检查（需要现有 Playwright / Edge）：','', '```powershell',
    ...r.pages.map(p=>`python controller_regression.py --headless --case quarter --html "${p.html}"`),'```','');
  return lines.join('\n');
}
const tmpRoot=path.resolve(dir,'tmp');
function safeDir(p){
  const rel=path.relative(dir,p);assert(rel && !rel.startsWith('..') && !path.isAbsolute(rel),'invalid report directory');
  let part=path.resolve(dir);for(const next of rel.split(path.sep)){
    part=path.join(part,next);if(!fs.existsSync(part))fs.mkdirSync(part);
    const st=fs.lstatSync(part);assert(st.isDirectory() && !st.isSymbolicLink(),'refusing linked report directory');
  }
}
export function writeBundle(out,doc,reports=null){
  out=path.resolve(out);assert(out===finalDir || path.dirname(out)===tmpRoot,'only final or isolated test directory is writable');
  safeDir(out);safeDir(tmpRoot);
  const pageFiles=finalPages.map(p=>p.id+'.json'),known=['summary.json','REPORT.md',...pageFiles];
  const lock=path.join(tmpRoot,`final-publish-${sha(out).slice(0,16)}.lock`);
  const fd=fs.openSync(lock,'wx');let stage;
  try{
    const present=fs.readdirSync(out);
    for(const f of present)assert(known.includes(f) && fs.lstatSync(path.join(out,f)).isFile(),'unexpected final artifact; refusing to overwrite');
    if(reports===null){
      assert(doc.status==='PENDING' && doc.passed===null,'invalid initialization');
      if(present.length)assert(!present.some(f=>pageFiles.includes(f)) && present.includes('summary.json') && readJson(path.join(out,'summary.json')).status==='PENDING','refusing to reset measured or partial final evidence');
    }else assert(reports.length===finalPages.length && doc.binding,'incomplete final evidence');
    stage=fs.mkdtempSync(path.join(tmpRoot,'final-stage-'));const publish=[];
    if(reports)for(const [i,f] of pageFiles.entries()){
      const file=path.join(stage,f);save(file,{...reports[i],finalBinding:{runAt:doc.runAt,page:doc.binding.pages[i],sourceBytesSha256:doc.binding.sourceBytesSha256,guidanceSha256:doc.binding.guidanceSha256}});
      doc.pages[i].artifact=f;doc.pages[i].artifactSha256=sha(fs.readFileSync(file));publish.push(f);
    }
    fs.writeFileSync(path.join(stage,'REPORT.md'),render(doc),'utf8');save(path.join(stage,'summary.json'),doc);
    // The manifest is the last replacement; an interrupted publish never authenticates a mixed set.
    for(const f of [...publish,'REPORT.md','summary.json'])fs.renameSync(path.join(stage,f),path.join(out,f));
  }finally{
    if(stage){for(const f of fs.readdirSync(stage))fs.unlinkSync(path.join(stage,f));fs.rmdirSync(stage);}
    fs.closeSync(fd);fs.unlinkSync(lock);
  }
}
export function publishMeasured(out,base,binding,reports,strict=false,receipt=null){
  const doc=assess(base,binding,reports,strict,receipt);writeBundle(out,doc,reports);return doc;
}
const usage=`node harness/final-report.mjs --init
node harness/final-report.mjs --run --expect-root-sha256 ROOT [--expect-website-sha256 WEBSITE] [--strict-pareto]
--init never reads a candidate or runs a page; --run never imports candidate results.`;
async function main(args){
  const {values:o}=parseArgs({args,options:{help:{type:'boolean'},init:{type:'boolean'},run:{type:'boolean'},'expect-root-sha256':{type:'string'},'expect-website-sha256':{type:'string'},'strict-pareto':{type:'boolean'}}});
  if(o.help){console.log(usage);return;}assert(!!o.init!==!!o.run,'choose --init or --run');
  const base=pinnedBaseline();
  if(o.init){assert(!o['expect-root-sha256'] && !o['expect-website-sha256'] && !o['strict-pareto'],'--init does not accept run options');writeBundle(finalDir,makePending(base));console.log(`PENDING (3 pages, no HTML run): ${path.join(finalDir,'REPORT.md')}`);return;}
  const expected=o['expect-root-sha256'];assert(validSha(expected),'--run requires the confirmed 64-character root SHA-256');
  const read=p=>fs.readFileSync(path.join(root,p)),bytes=finalPages.map(p=>read(p.html)),guidance=read(source);
  const binding=inspectInputs(guidance,bytes,expected,o['expect-website-sha256']??null),strict=!!o['strict-pareto'],reports=[];
  for(const [i,p] of finalPages.entries()){
    const file=path.join(root,p.html);console.log(`\n[${p.id}] ${file} | ${binding.pages[i].htmlSha256}`);
    try{reports.push(await benchmark(['--html',file,'--case','all',...(strict?['--strict-pareto']:[])],bytes[i]));}
    catch(e){reports.push({schema,kind:'benchmark-error',html:file,htmlSha256:binding.pages[i].htmlSha256,baselineHtmlSha256:base.htmlSha256,passed:false,failures:[e.message]});}
  }
  assert(guidance.equals(read(source)) && bytes.every((b,i)=>b.equals(read(finalPages[i].html))),'source or pages changed during measurement; not replacing final evidence');
  const doc=publishMeasured(finalDir,base,binding,reports,strict,read(receiptPath));
  console.log(`${doc.status} (data), ${doc.crossPage.matchedCases}/${names.length} cross-page, ${doc.browser.status} (browser): ${path.join(finalDir,'REPORT.md')}`);
  if(!doc.passed)process.exitCode=1;
}
if(process.argv[1] && import.meta.url===pathToFileURL(path.resolve(process.argv[1])).href)main(process.argv.slice(2)).catch(e=>{console.error(e.message);process.exitCode=1;});
