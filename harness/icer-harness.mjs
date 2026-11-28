import fs from 'node:fs';
import path from 'node:path';
import assert from 'node:assert/strict';
import {createHash} from 'node:crypto';
import {parseArgs} from 'node:util';
import {pathToFileURL} from 'node:url';
import {groups,names,root,primary,counterpart} from './cases.mjs';
import {runIsolated} from './worker.mjs';
import {compareCase,comparePair,exactPair,exactTwins,acceptance,summary} from './gates.mjs';
import {schema,originalPath,pinnedBaseline,readJson,detail,aggregateFailures,printDetail,outputPath,save} from './report.mjs';
const usage=`node harness/icer-harness.mjs [--html FILE] [--case NAME|GROUP]... [--output harness/reports/FILE.json]
  --compare [REPORT]  print baseline, candidate, absolute/percent deltas for every metric (pinned gates always active)
  --strict-pareto     also fail on per-case Pareto regressions; default reports them without conflating stats with acceptance
  --replay REPORT     replay persisted WASD via public step, without invoking the controller
  --max-ticks N       lower the fixed tick budget     --timeout-ms N    wall watchdog per case
  --list             list all case/group names      --help            show this text`;
function select(tokens){const set=new Set();for(const token of tokens.flatMap(s=>s.split(','))){
  const group=token==='all'?names:Object.hasOwn(groups,token)?groups[token]:names.includes(token)?[token]:null;
  if(!group)throw Error(`unknown case: ${token}`);group.forEach(n=>set.add(n));}assert(set.size,'empty case selection');return [...set];}
function dependencies(requested){const set=new Set();function add(n){if(!set.has(n)){if(counterpart(n))add(counterpart(n));set.add(n);}}requested.forEach(add);for(const [canonical,tile] of Object.entries(exactTwins))if(set.has(canonical))add(tile);return [...set];}
function integer(v,d){const n=Number(v??d);assert(Number.isSafeInteger(n)&&n>0,'expected a positive integer');return n;}
export async function benchmark(rawArgs=process.argv.slice(2),frozenBytes=null){
  const args=rawArgs.map((s,i)=>s==='--compare'&&(!rawArgs[i+1]||rawArgs[i+1].startsWith('--'))?'--compare=pinned':s);
  const {values:o}=parseArgs({args,options:{html:{type:'string'},case:{type:'string',multiple:true},output:{type:'string'},
    list:{type:'boolean'},help:{type:'boolean'},compare:{type:'string'},'strict-pareto':{type:'boolean'},replay:{type:'string'},'max-ticks':{type:'string'},'timeout-ms':{type:'string'}}});
  if(o.help){console.log(usage);return;}if(o.list){console.log(`all: ${names.length} cases`);for(const [g,ns] of Object.entries(groups))console.log(`${g}: ${ns.join(', ')}`);return;}
  const base=pinnedBaseline(),extra=o.compare && o.compare!=='pinned'?path.resolve(o.compare):null;
  const other=extra && path.relative(extra,originalPath)!=='' ? readJson(extra):null;
  if(other)assert((other.schema===schema || other.schema===1) && other.metrics,'unsupported comparison report');
  const archive=o.replay?readJson(o.replay):null;if(archive)assert(archive.schema===schema && archive.metrics,'unsupported replay archive');
  const requested=select(o.case??(archive?Object.keys(archive.metrics):['all'])),selected=archive?requested:dependencies(requested);
  const maxTicks=integer(o['max-ticks'],6000),timeout=integer(o['timeout-ms'],90000);
  const htmlPath=path.resolve(o.html??path.join(root,'index.html')),bytes=frozenBytes??fs.readFileSync(htmlPath),html=bytes.toString('utf8');
  const output=outputPath(o.output,[htmlPath,o.replay,extra]);
  const report={schema,kind:archive?'replay':'benchmark',html:htmlPath,htmlSha256:createHash('sha256').update(bytes).digest('hex'),
    baselineHtmlSha256:base.htmlSha256,additionalBaseline:extra,node:process.version,tickRate:20,maxTicks,wallTimeoutMs:timeout,
    requested,dependencies:selected.filter(n=>!requested.includes(n)),metrics:{},comparison:{},pairs:{},aggregates:{},strictPareto:!!o['strict-pareto'],paretoFailures:[],failures:[]};
  console.log(`${report.kind} ${selected.length} cases | HTML ${report.htmlSha256} | original ${base.htmlSha256}`);
  const fail=(scope,why)=>report.failures.push(...why.map(f=>`${scope}: ${f}`));
  for(const n of selected){const t=performance.now();
    try{
      const record=archive?.metrics[n];if(archive)assert(record?.replay && record.replay.verifiedTicks===record.ticks,`missing or incomplete recording: ${n}`);
      const m=report.metrics[n]=await runIsolated({html,name:n,maxTicks,record},timeout);m.wallMs=performance.now()-t;
      if(archive){m.sourceFinished=record.finished;m.sourceTimedOut=record.timedOut;
        if(!record.finished || record.timedOut)fail(n,['recorded failure reproduced; an unfinished/timed-out trajectory is not a passing run']);
        console.log(`REPLAY ${n}: ${m.verifiedTicks} ticks ${m.trajectorySha256}`);continue;}
      const checks=acceptance(n,m,base.metrics[n]),cmp=compareCase(m,base.metrics[n],n);
      const entry=report.comparison[n]={metrics:detail(m,base.metrics[n],n),failures:checks,paretoFailures:cmp.failures};
      report.paretoFailures.push(...cmp.failures.map(f=>`${n}: ${f}`));
      if(other){entry.additional={covered:!!other.metrics[n],metrics:detail(m,other.metrics[n],n)};}
      fail(n,checks);console.log(`${checks.length?'FAIL':'PASS'} ${n}: finished=${m.finished} ticks=${m.ticks} s=${m.seconds.toFixed(2)} progress/tick=${m.progressPerTick.toFixed(5)} RMS/max=${m.rmsCrossTrack.toFixed(4)}/${m.maxCrossTrack.toFixed(4)} hull-off=${m.offIceTicks} all-ground=${m.fullyOffIceTicks}`);
      if(o.compare){printDetail(n,entry.metrics);if(entry.additional)printDetail(n+' / additional',entry.additional.metrics);}
    }catch(e){report.metrics[n]={finished:false,timedOut:/timeout/i.test(e.message),wallMs:performance.now()-t,error:e.message};
      report.comparison[n]={metrics:detail({},base.metrics[n],n),failures:[e.message],paretoFailures:[e.message]};report.paretoFailures.push(`${n}: ${e.message}`);fail(n,[e.message]);console.error(`ERROR ${n}: ${e.message}`);if(o.compare)printDetail(n+' / unavailable',report.comparison[n].metrics);}
  }
  if(!archive){
    for(const n of selected)if(counterpart(n)){const rel=report.pairs[n]=comparePair(n,counterpart(n),report.metrics,base.metrics);report.paretoFailures.push(...rel.failures.map(f=>`${n}/${rel.reference}: ${f}`));
      rel.exact=exactPair(n,report.metrics[n],report.metrics[rel.reference]);
      if(rel.exact){fail(n+'/'+rel.reference,rel.exact.failures);report.comparison[n].failures.push(...rel.exact.failures);console.log(`EXACT ${rel.reference} / ${n}: ${rel.exact.failures.length?'FAIL':'PASS'} (keys, tape, tick-state SHA)`);}
      if(o.compare && rel.actual)printDetail(n+' / pair gap',detail(rel.actual,rel.original));}
    for(const [label,subset] of [['selected',selected],['primary',selected.filter(n=>primary.includes(n))]])if(subset.length){
      const actual=summary(report.metrics,subset),before=summary(base.metrics,subset),issues=[];
      if(actual.finished!==subset.length)issues.push('incomplete aggregate');
      if(label==='primary' && !(actual.ticks<before.ticks && actual.rmsCrossTrack<before.rmsCrossTrack-1e-9 && actual.offIceTicks<=before.offIceTicks))issues.push('primary aggregate must be faster, lower weighted RMS, no more hull-off');
      report.paretoFailures.push(...aggregateFailures(actual,before).map(f=>`${label} aggregate: ${f}`));
      const e=report.aggregates[label]={scope:subset,completeFive:primary.every(n=>subset.includes(n)),baseline:before,actual,metrics:detail(actual,before,label==='primary'?'primary-aggregate':'selected-aggregate'),failures:issues};
      fail(label+' aggregate',issues);console.log(`${label}${label==='primary' && subset.length<5?' (subset of five)':''}: finished ${actual.finished}/${actual.cases}, ticks ${before.ticks} -> ${actual.ticks??'n/a'}, RMS ${before.rmsCrossTrack.toFixed(4)} -> ${actual.rmsCrossTrack?.toFixed(4)??'n/a'}, hull-off ${before.offIceTicks} -> ${actual.offIceTicks??'n/a'}`);
      if(o.compare)printDetail(label+' aggregate',e.metrics);
    }
  }
  report.acceptancePassed=report.failures.length===0;report.paretoPassed=archive?null:report.paretoFailures.length===0;
  report.passed=report.acceptancePassed && (!report.strictPareto || report.paretoPassed!==false);save(output,report);
  if(!archive)console.log(`acceptance=${report.acceptancePassed?'PASS':'FAIL'} | Pareto=${report.paretoPassed?'PASS':'FAIL'} (${report.paretoFailures.length} deltas; ${report.strictPareto?'gating':'diagnostic'})`);
  if(report.strictPareto && report.paretoFailures.length)console.error(report.paretoFailures.map(s=>'  [Pareto] '+s).join('\n'));
  if(!report.passed){console.error(report.failures.map(s=>'  - '+s).join('\n'));}
  console.log(`${report.passed?'PASS':'FAIL'} | ${report.failures.length} acceptance findings${output?' | '+output:''}`);
  return report;
}
if(process.argv[1] && import.meta.url===pathToFileURL(path.resolve(process.argv[1])).href)benchmark().then(r=>{if(r && !r.passed)process.exitCode=1;}).catch(e=>{console.error(e.message);process.exitCode=1;});
