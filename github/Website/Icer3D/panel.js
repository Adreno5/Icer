const $=id=>document.getElementById('i3'+id);
const root=document.getElementById('ice3'), exp=IcerExperiments, driver=IcerDriver;
const params=new URLSearchParams(location.search),smoke=params.has('windowTest');
const icons={
  open:'M3 18V6h7l2 3h9v3M3 18l3-6h16l-3 7H3Z',save:'M12 3v12m-5-5 5 5 5-5M4 16v4h16v-4',
  play:'M7 4v16l13-8Z',pause:'M7 5v14M17 5v14',prev:'M6 5v14M18 5 9 12l9 7Z',
  next:'M18 5v14M6 5l9 7-9 7Z',end:'M20 5v14M3 6l7 6-7 6ZM11 6l7 6-7 6Z',
  dice:'M5 3h14q2 0 2 2v14q0 2-2 2H5q-2 0-2-2V5q0-2 2-2ZM8 8h.1M12 12h.1M16 16h.1',
  back:'M4 11a8 8 0 1 1 2 7M4 4v7h7',fit:'M3 9V3h6m6 0h6v6m0 6v6h-6M9 21H3v-6M9 12h6m-3-3v6',
  lab:'M9 3h6m-5 0v6l-6 10q-1 2 2 2h12q3 0 2-2L14 9V3M8 14h8',
  shuffle:'M3 6h3c5 0 6 12 12 12h3l-3-3m3 3-3 3M3 18h3c5 0 6-12 12-12h3l-3-3m3 3-3 3',
  cube:'M12 2 3 7v10l9 5 9-5V7ZM3 7l9 5 9-5m-9 5v10'
};
const icon=k=>'<svg viewBox="0 0 24 24" width="16" height="16" fill="'+(k==='play'?'currentColor':'none')+'" stroke="currentColor" stroke-width="'+(k==='pause'?3.5:1.8)+'" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="'+icons[k]+'"/></svg>';
root.querySelectorAll('i[data-icon]').forEach(i=>i.innerHTML=icon(i.dataset.icon));
const random=()=>crypto.getRandomValues(new Uint32Array(1))[0];
const clamp=(v,lo,hi)=>Math.max(lo,Math.min(hi,v));
const names={drops:'多层跑酷',islands:'方形冰岛',mixed:'混合跑酷',river:'落水与流水',up:'上升气泡柱',down:'岩浆下拉柱',gap:'断开的冰岛',rise:'禁止跳高',
  narrow:'单格绕障',thin:'单格跑酷',web:'交错蜘蛛网',blue:'蓝冰换道'};
const stages={grid:'铺设间隔冰岛',start:'设置起点',shorten:'缩短间隔',try:'枚举按键',place:'确认落点',
  reject:'撤销候选',undo:'回溯上一段',finish:'延长终点冰面',decoy:'加入干扰分支',lower:'铺设下层冰面',hazard:'测试沿途障碍',
  verified:'全程复跑通过',loaded:'地图就绪',flood:'从终点反查',dead:'排除孤立区域',guide:'连接候选路线',
  expand:'模拟按键',rewind:'回看失误前的路线',solved:'找到可行开法',failed:'本轮未通过',drive:'驾驶'};
const allSteps=['build','plan','drive'], titles=['生成记录','寻路记录','驾驶记录'];
const rates={build:'10',plan:'1',drive:'1'};
$('rate').onchange=()=>{rates[step]=$('rate').value;};
const world=document.getElementById('i3scene');
let scene,asset,kind='drops',job=0,map,streams,step='build',index=0,playing=false,elapsed=0,
    active='',current,chartDirty=true,batchJob=0,report=[],noticeTimer,travel=[],ready=false;
const workers=new Map();
function workerURL(builder){
  const engine=builder?IcerCourse.installCourse:IcerDriver.installDriver;
  return URL.createObjectURL(new Blob(['"use strict";(',IcerParkour.installParkour.toString(),')(self);\n(',
    engine.toString(),')(self,IcerParkour);\n(',exp.installExperiments.toString(),
    ')(self,IcerParkour);IcerExperiments.runWorker();'],{type:'text/javascript'}));
}
const urls=[workerURL(false),workerURL(true)];
function cancel(scope){
  for(const [w,c] of workers)if(c.scope===scope)c.stop();
}
function compute(data,onEvents,scope='map'){
  return new Promise((resolve,reject)=>{
    const w=new Worker(urls[Number(!!data.build)]);
    const stop=()=>{w.terminate();workers.delete(w);resolve(null);};
    workers.set(w,{scope,stop});
    w.onmessage=({data:m})=>{
      if(m.events){onEvents?.(m.events);return;}
      if(m.error)reject(Error(m.error));else resolve(m);
      stop();
    };
    w.onerror=e=>{reject(Error(e.message||'工作线程意外退出'));stop();};
    w.postMessage({...data,trace:!!onEvents});
  });
}
function notify(text,ms=3800){
  clearTimeout(noticeTimer);
  $('notice').textContent=text;$('notice').hidden=!text;
  if(text&&ms)noticeTimer=setTimeout(()=>{$('notice').hidden=true;},ms);
}
const blockKey=b=>b.x+','+b.y+','+b.z;
function assembly(events){
  let position=-1,rows=[],placed=new Map();
  return i=>{
    if(events[i]?.stage==='verified'||events[i]?.stage==='loaded')return map.blocks;
    if(i<position){placed=new Map();position=-1;rows=[];}
    let changed=false;
    while(position<i){
      const e=events[++position];
      if(!e.blocks?.length||e.stage==='reject')continue;
      changed=true;
      for(const b of e.blocks){
        if(e.stage==='undo')placed.delete(blockKey(b));else placed.set(blockKey(b),b);
      }
    }
    if(changed)rows=Array.from(placed.values());
    return rows;
  };
}
function points(track){
  if(!track)return [];
  return Array.from({length:track.length/3},(_,i)=>({x:track[i*3],y:track[i*3+1],z:track[i*3+2]}));
}
function sequence(keys){
  const out=[];
  for(let i=0;i<keys.length;){
    let j=i+1;
    while(j<keys.length&&keys[j]===keys[i])j++;
    out.push(exp.labels[keys[i]]+' × '+(j-i));i=j;
  }
  return out.join('  →  ');
}
function setText(id,v){const el=$(id);if(el.textContent!==String(v))el.textContent=v;}
function line(el,tag,txt){const q=document.createElement(tag);q.textContent=txt;el.append(q);return q;}
function stats(pairs){
  $('stats').replaceChildren();
  for(const [l,n] of pairs)line(line($('stats'),'span',l),'b',n);
}
function status(label,bad=false){
  setText('badge',label);$('badge').classList.toggle('bad',bad);
}
function toggle(v){
  playing=v;elapsed=0;
  $('play').innerHTML=icon(playing?'pause':'play');
  $('play').setAttribute('aria-label',playing?'暂停':'播放');
}
function switchStep(to,i=0,play=false){
  if(!streams?.[to].length)return;
  step=to;index=clamp(i,0,streams[to].length-1);
  $('rate').value=rates[step];
  for(const b of $('tabs').children)b.setAttribute('aria-pressed',String(b.dataset.step===step));
  setText('title',titles[allSteps.indexOf(step)]);
  $('meters').hidden=step!=='drive';
  const legend=step==='build'?[['#ffdb72','试算轨迹'],['#65ffb1','可落冰'],['#ff806a','淘汰']]:
    step==='plan'?[['#58edb5','引导线'],['#67deff','探索中'],['#ff806a','淘汰'],['#ffdb72','预测']]:
    [['#58edb5','引导线'],['#ffdb72','实际航迹']];
  $('legend').replaceChildren();
  for(const [ink,txt] of legend){
    const span=line($('legend'),'span',txt),dot=document.createElement('b');
    dot.style.backgroundColor=ink;span.prepend(dot);
  }
  chartDirty=true;toggle(play);paint();
}
function controls(){
  const has=!!scene&&!!map;
  for(const b of $('tabs').children)b.disabled=!streams?.[b.dataset.step]?.length;
  for(const k of ['run','save'])$(k).disabled=!has||active==='build'||k==='run'&&active==='plan';
  for(const k of ['play','prev','next','range','end','replay'])$(k).disabled=!has||!streams?.[step]?.length;
  for(const k of ['load','generate','repeat','dice','batch','demo'])$(k).disabled=!scene;
}
function buildInfo(e){
  const s=e.stats??{};
  status(e.stage==='verified'?'可达已验证':e.stage==='loaded'?'等待寻路':e.leg?'第 '+e.leg+' 段':'生成中');
  stats(e.stats?[['按键组合',s.traces],['可行落点',s.valid],['回溯',s.backtracks]]:
    [['方块',map.blocks.length],['起点高度',map.spawn.y.toFixed(1)],['终点高度',map.goal.y.toFixed(1)]]);
  let why={
    grid:'先把方形冰岛分开，船无法直接滑过六格空隙。',
    start:'放下船，记录初始位置和朝向。',shorten:'扩大相邻冰岛，试算真实的按键能否让船靠稳。',
    place:'在实际冰面上重新按键复跑，保留能稳定落地的方案。',reject:e.stop,undo:'前方找不到能接上的下一段，移除这一段再试。',
    finish:'给终点增加一段滑行空间。',decoy:'铺设额外支路，再验证原先的地图是否仍然可通行。',
    hazard:'加入'+({web:'蜘蛛网',bars:'铁栏杆',cake:'蛋糕',candles:'蜡烛'})[e.kind]+'后，从起点完整复跑成功。',
    lower:'在同一水平位置加入较低的冰层。',loaded:'驾驶器将从起点出发，只读取方块、起点和终点。',
    verified:'生成器用 '+e.ticks+' 刻验证了通路。Icer 将单独寻路，拿不到这套按键。'
  }[e.stage];
  let what=stages[e.stage];
  if(e.stage==='try'){
    what='第 '+e.leg+' 段 · 组合 '+e.code+' / '+e.total;
    why=(e.combination?e.combination.map(i=>exp.labels[i]).join(' → ')+'，每 '+e.hold+' 刻换键，末组保持。':
      '推 '+e.push+' 刻，滑 '+e.coast+' 刻，转向提前量 '+e.lead+'。')+
      (e.trials.length?' '+e.trials.filter(t=>t.ok).length+' / '+e.trials.length+' 个落点可行。':' ')+e.stop;
    for(const t of e.trials){
      const item=line($('list'),'span',t.reason);
      line(item,'b',[t.x,t.y,t.z].join(' / '));
    }
  }
  if(e.keys?.length)line($('list'),'div',sequence(e.keys));
  if(e.stage==='verified')line($('list'),'div',map.blocks.length+' 格方块 · '+s.placements+' 次落点检查 · '+s.decoys+' 格干扰 · '+s.hazards+' 处障碍');
  setText('what',what);setText('why',why);
}
function planInfo(e){
  const s=e.stats??{};
  const failed=e.stage==='failed';
  status(failed?'未完成':e.stage==='solved'?'复跑通过':active==='plan'?'并行搜索中':'寻路回放',failed);
  stats([['反查表面',e.visited??s.visited??0],['模拟刻数',s.checks??0],['淘汰分支',s.pruned??0]]);
  setText('what',stages[e.stage]+(e.mask!=null?' · '+exp.labels[e.mask]:''));
  setText('why',({
    flood:'从终点倒过来查找可能到达的落点。青色点是本轮新找到的表面。',
    dead:'红色点没有在本轮连到终点。搜索范围有限，实际通行仍以按键复跑为准。',
    guide:'绿色虚线标出候选路线。接下来会逐刻试开，检查碰撞和落点。',
    rewind:'第 '+e.from+' 刻进展受阻。回看模拟的第 '+s.depth+' 刻，改用 '+e.width+' 条分支，每 '+e.stride+' 刻换一次按键'+(e.momentum?'，优先保留起步速度。':'。'),
    expand:'向前试开到第 '+s.depth+' 刻，保留 '+(e.front?.length??0)+' 种不同的速度、位置和朝向。',
    solved:'用独立求出的 '+s.depth+' 刻按键，从起点重新开到了终点。',failed:e.reason
  })[e.stage]);
  if(current.plans)for(const [j,p] of current.plans.entries()){
    const item=line($('list'),'span',['平衡','优先推进','精细转向','极速'][j]??'方案 '+(j+1));
    line(item,'b',p?(p.result.ok?p.result.keys.length+' 刻':'未通过')+' · '+Math.round(p.ms)+' ms':'计算中');
  }
}
function driveInfo(e){
  const s=e.at,last=index===streams.drive.length-1;
  const mode=e.kind==='air'?(s.vy>0?'上升':'下落'):e.kind==='water'?(e.bubble>0?'上升柱':e.bubble<0?'下拉柱':'水中'):'冰面';
  status(last?'到达终点':mode);
  stats([['时间 / 秒',(index/20).toFixed(2)],['航程 / 格',e.distance.toFixed(1)],['刻数',index]]);
  setText('what',last?'按键复跑完成':exp.labels[e.mask]+' · '+mode);
  setText('why',s.bubbleTime?'持续接触，剩余 '+s.bubbleTime+' 刻触发气泡效果。':
    e.kind==='air'?'保留离开边缘时的惯性，按重力和空气阻尼预测落点。':
    e.focus<.6?'两侧还有空间，船可以顺着惯性切弯。':'船底余量较小，按实际支撑和碰撞约束控制。');
  for(const [key,v] of [['位置 X / Y / Z',[s.x,s.y,s.z].map(x=>x.toFixed(2)).join(' / ')],
    ['船头 / 角速度',s.yaw.toFixed(1)+'° / '+s.omega.toFixed(1)+'°'],['水下时间',s.underwaterTicks+' 刻']])
    line(line($('list'),'span',key),'b',v);
  setText('speed',e.speed.toFixed(2));setText('alt',s.y.toFixed(2));setText('vy',(20*s.vy).toFixed(2)+' 格/秒');
  setText('focus',Math.round(e.focus*100)+'%');
  for(const k of $('keys').children)k.classList.toggle('on',!!IcerParkour.actions[e.mask][k.textContent.toLowerCase()]);
}
function chart(events){
  const canvas=$('chart'),w=canvas.width=Math.max(12,Math.floor(canvas.clientWidth*devicePixelRatio));
  const c=canvas.getContext('2d'),n=events.length,dx=w/n;
  const peak=step==='drive'?Math.max(1,...events.map(e=>e.speed)):1;
  for(let i=0;i<n;i++){
    const e=events[i],drop=e.stage==='undo'||e.stage==='reject'||e.stage==='failed';
    const v=step==='drive'?e.speed/peak:e.stage==='try'?e.trials.some(t=>t.ok)?.48:.22:e.stage==='expand'?.63:.95;
    c.fillStyle=drop||e.stage==='dead'?'#e37f74':['place','verified','guide','solved'].includes(e.stage)?'#68e6b6':
      e.kind==='air'?'#ffdb72':v<.4?'#345369':'#579fbe';
    c.fillRect(i*dx,31-28*v,Math.max(1,dx-1),28*v+1);
  }
  chartDirty=false;
}
function log(events){
  const list=$('log');list.replaceChildren();
  const start=clamp(index-3,0,Math.max(0,events.length-7));
  for(let i=start;i<Math.min(start+7,events.length);i++){
    const e=events[i],btn=line(list,'button','');
    btn.setAttribute('aria-pressed',String(i===index));
    btn.onclick=()=>seek(i);
    line(btn,'small',String(i+(step==='drive'?0:1)).padStart(3,'0'));
    btn.append(e.stage==='try'?'第 '+e.leg+' 段 · 组合 '+e.code:e.stage==='drive'?exp.labels[e.mask]:stages[e.stage]);
    const right=e.stage==='try'?e.trials.filter(p=>p.ok).length+' / '+e.trials.length:
      e.stage==='drive'?e.speed.toFixed(1)+' 格/秒':e.stage==='expand'?e.stats.depth+' 刻':
      e.blocks?.length?e.blocks.length+' 格':e.front?.length?e.front.length+' 点':'';
    line(btn,'span',right);
  }
}
function paint(){
  controls();
  if(!map||!streams[step]?.length)return;
  const events=streams[step],e=events[index];
  $('range').max=Math.max(1,events.length-1);$('range').value=index;
  $('range').disabled=events.length<2;
  setText('time',step==='drive'?index+' / '+(events.length-1)+' 刻':(index+1)+' / '+events.length);
  if(chartDirty)chart(events);
  log(events);$('list').replaceChildren();
  let rows=map.blocks,at=e.at??map.spawn,route=[],path=[],trials=[],front=[],lost=[],look=null;
  let finish=true;
  if(step==='build'){
    rows=current.assemble(index);
    if(e.stage==='reject')rows=rows.concat(e.blocks);
    finish=['verified','loaded'].includes(e.stage);
    trials=e.trials??[];
    path=points(e.track);look=path.at(-1);
    buildInfo(e);
  }else if(step==='plan'){
    // Scrubbing across a rewind must show the route that was being tested
    // at the time, even if a later attempt took a different branch.
    if(['guide','expand','rewind','solved','failed'].includes(e.stage)){
      for(let i=index;i>=0;i--)if(events[i].route){route=events[i].route;break;}
    }
    path=e.path??(e.stage==='solved'?travel:[]);
    if(e.stage==='flood'||e.stage==='dead'){
      for(let i=0;i<=index;i++)(events[i].stage==='dead'?lost:front).push(...(events[i].front??[]));
    }else {front=e.front??[];lost=e.lost??[];}
    planInfo(e);
  }else{
    route=current.route;path=travel.slice(0,index+1);
    look=travel[Math.min(index+10,travel.length-1)];
    driveInfo(e);
  }
  scene.display({rows,at,route,path,front,lost,trials,finish,dashed:e.stage==='try',look,phase:e.phase});
}
function seek(i){
  toggle(false);index=clamp(i,0,streams[step].length-1);paint();
}
function reset(name,seed){
  cancel('map');++job;toggle(false);notify('');
  streams={build:[],plan:[],drive:[]};current={assemble:assembly(streams.build),route:[]};
  travel=[];step='build';index=0;chartDirty=true;active='build';map=null;
  setText('mapname',name);setText('seedLabel',seed!=null?'#'+seed:'');
  controls();status('生成中');
  return job;
}
function loadMap(data){
  map=data;scene.setMap(map);active='';$('boot').hidden=true;ready=true;
}
function settings(){
  const read=id=>{
    if(!$(id).checkValidity()||!Number.isInteger($(id).valueAsNumber))throw Error('请输入范围内的整数');
    return $(id).valueAsNumber;
  };
  return {kind,seed:read('seed'),legs:read('legs'),depth:Number($('depth').value)};
}
async function generate(fresh=true,preview=false,override){
  rates.build=$('rate').value='10';
  if(fresh)$('seed').value=random();
  const options={...settings(),kind:override??kind};
  const id=reset(names[options.kind],options.seed);
  const out=await compute({build:options},chunk=>{
    streams.build.push(...chunk);let e=chunk.at(-1);
    if(e.stats)stats([['按键组合',e.stats.traces],['可行落点',e.stats.valid],['回溯',e.stats.backtracks]]);
    setText('what',stages[e.stage]);setText('why','正在第 '+e.leg+' 段试算船的位置和速度。');
  });
  if(!out||id!==job)return;
  loadMap(out.result.map);
  current.autoplay=!preview&&$('auto').checked;
  switchStep('build',preview?streams.build.length-1:0,!preview);
}
function load(data,name){
  const clean=exp.terrain(data);driver.validate(clean);
  reset(name);loadMap(clean);
  streams.build.push({stage:'loaded',at:map.spawn});switchStep('build');
}
async function run(auto=true){
  if(!map||active)return;
  current.autoplay=false;
  const id=++job;active='plan';toggle(false);travel=[];notify('');
  streams.drive=[];streams.plan=[];
  const branches=exp.profiles.map(()=>[]),plans=current.plans=exp.profiles.map(()=>null);
  current.route=[];current.drive=auto;controls();status('并行搜索中');
  const runOne=async(_,profile)=>{
    const output=await compute({profile,map},events=>{
      if(job!==id)return;
      const log=branches[profile];
      log.push(...events);
      if(!profile){
        chartDirty=true;
        const guide=events.find(e=>e.stage==='guide');
        if(guide)current.route=guide.route;
        if(!streams.plan.length){streams.plan=log;switchStep('plan',0,auto);}
      }
    });
    if(job===id)plans[profile]=output;
  };
  await Promise.all(exp.profiles.map(runOne));
  if(job!==id)return;
  active='';
  const ranked=plans.filter(p=>p?.result.ok).sort((a,b)=>a.result.keys.length-b.result.keys.length);
  const winner=ranked[0]??plans.reduce((a,b)=>a.result.stats.depth>=b.result.stats.depth?a:b);
  const result=winner.result;
  const log=branches[plans.indexOf(winner)];
  current.route=result.route??log.findLast(e=>e.route)?.route??[];
  if(result.ok){
    streams.drive=exp.replay(map,result.keys);travel=streams.drive.map(e=>e.at);
    let d=0;
    streams.drive.forEach((e,i)=>{
      if(i)d+=Math.hypot(e.at.x-travel[i-1].x,e.at.z-travel[i-1].z);
      e.distance=d;
    });
  }else{
    log.push({stage:'failed',reason:result.reason,stats:result.stats});
    notify(result.reason+'。可以回看寻路过程。',5800);
  }
  const start=streams.plan===log?index:0;
  const resume=step==='plan'?playing:auto;
  streams.plan=log;
  if(step==='plan'||!branches[0].length)switchStep('plan',start,resume);
  else controls();
  return result;
}
function guarded(fn){
  return (...args)=>Promise.resolve().then(()=>fn(...args)).catch(err=>{
    console.error(err);cancel('map');active='';toggle(false);controls();
    status('未完成',true);notify(err.message||String(err),7200);
    if(!map){setText('what','本次未生成可用地图');setText('why',err.message);$('boot').hidden=true;}
  });
}
function advance(ms){
  if(!playing||!map)return;
  elapsed+=ms*Number($('rate').value);
  const events=streams[step];
  let moved=false;
  while(index<events.length-1){
    const e=events[index];
    const delay=step==='drive'?50:e.stage==='try'?Math.min(25,720/e.total):
      ['place','shorten','undo','start','guide','grid'].includes(e.stage)?370:
        step==='build'?65:Math.min(40,3300/events.length);
    if(elapsed<delay)break;
    elapsed-=delay;index++;moved=true;
    if(Number($('rate').value)<=1&&['place','shorten','undo','start','grid','guide'].includes(events[index].stage))break;
  }
  if(moved||chartDirty)paint();
  if(index===events.length-1&&!active&&elapsed>(step==='drive'?50:480)){
    toggle(false);
    if(step==='build'&&current.autoplay)guarded(run)();
    else if(step==='plan'&&current.drive&&streams.drive.length){
      if(scene.mode()==='overview')scene.choose('side');
      switchStep('drive',0,true);
    }
  }
}
function save(name,value){
  const a=document.createElement('a');
  a.download=name;
  a.href=URL.createObjectURL(new Blob([JSON.stringify(value)],{type:'application/json'}));
  a.click();setTimeout(()=>URL.revokeObjectURL(a.href),5000);
}
async function batch(){
  if($('batch').dataset.busy){
    ++batchJob;cancel('batch');return;
  }
  const base=settings(),id=++batchJob;report=[];$('report').disabled=true;
  $('batch').dataset.busy='true';setText('batch','停止盲测');
  try{
    for(let i=0;i<10&&id===batchJob;i++){
      const opts={...base,seed:random()};
      const row={...opts,ok:false};
      setText('batchInfo','第 '+(i+1)+' / 10 张 · '+names[base.kind]+' #'+opts.seed);
      try{
        const data=await compute({build:opts},null,'batch');if(!data)break;
        const map=data.result.map;
        row.generated=true;row.generateMs=data.ms;row.solveMs=0;
        for(let j=0;j<exp.profiles.length;j++){
          const test=await compute({map,profile:j},null,'batch');if(!test)break;
          row.solveMs+=test.ms;row.stats=test.result.stats;
          if(test.result.ok){
            row.ticks=exp.replay(map,test.result.keys).length-1;row.ok=true;delete row.reason;break;
          }
          row.reason=test.result.reason;
        }
      }catch(error){row.reason=error.message;}
      if(id===batchJob)report.push(row);
    }
  }finally{
    delete $('batch').dataset.busy;setText('batch','随机盲测 10 张');
    $('report').disabled=!report.length;
    const failed=report.filter(r=>!r.ok);
    setText('batchInfo','已复跑通过 '+(report.length-failed.length)+' / '+report.length+' 张。'+
      (failed.length?'未通过的种子 '+failed.map(t=>t.seed).join('、'):''));
  }
}
function show(open){
  if(open)globalThis.iceBoatLab?.pause();
  else toggle(false);
  document.body.classList.toggle('ice3-open',open);root.hidden=!open;
  window.dispatchEvent(new Event('resize'));
  if(open){scene?.resize();chartDirty=true;if(map)paint();}
}
$('flat').onclick=()=>show(false);$('return').onclick=()=>show(true);
$('convert').onclick=guarded(()=>{
  const data=iceBoatLab.volumeMap();
  show(true);
  if(!scene)throw Error('请先打开 WebView2 窗口读取原版资源');
  load(data,'来自平面编辑器');
});
$('home').onclick=()=>scene?.choose('overview');
$('more').onclick=()=>{$('extra').hidden=!$('extra').hidden;};
$('demo').onclick=guarded(()=>{
  const key=$('case').value;
  return key==='mixed'?generate(true,false,key):load(exp.sample(key),names[key]);
});
$('batch').onclick=guarded(batch);
$('report').onclick=()=>save('icer-results.json',report);
$('load').onclick=()=>$('file').click();
$('file').onchange=guarded(async e=>{
  const f=e.target.files[0];e.target.value='';if(!f)return;
  if(f.size>32000000)throw Error('地图过大');
  const data=JSON.parse(await f.text());
  if([1,2,3].includes(data.version)){
    iceBoatLab.importData(data);load(iceBoatLab.volumeMap(),f.name);
  }else load(data,f.name);
});
$('save').onclick=()=>save('icer-'+($('seedLabel').textContent.slice(1)||'map')+'.json',exp.terrain(map));
for(const b of $('kinds').children)b.onclick=()=>{
  kind=b.dataset.kind;
  for(const choice of $('kinds').children)choice.setAttribute('aria-pressed',String(b===choice));
};
$('generate').onclick=$('dice').onclick=guarded(()=>generate());
$('repeat').onclick=guarded(()=>generate(false));
$('run').onclick=guarded(()=>run());
$('prev').onclick=()=>seek(index-1);$('next').onclick=()=>seek(index+1);
$('end').onclick=()=>seek(streams[step].length-1);
$('range').oninput=()=>seek(Number($('range').value));
$('replay').onclick=()=>switchStep(step,0,true);
$('play').onclick=()=>{
  if(!playing&&index===streams[step].length-1){index=0;paint();}
  toggle(!playing);
};
for(const b of $('tabs').children)b.onclick=()=>switchStep(b.dataset.step);
window.addEventListener('keydown',e=>{
  if(root.hidden||!map||e.ctrlKey||e.metaKey||e.altKey||/^(INPUT|SELECT|TEXTAREA)$/.test(e.target.tagName))return;
  const id={Space:'play',ArrowLeft:'prev',ArrowRight:'next',End:'end',KeyF:'fit'}[e.code];
  const camera={Digit1:'overview',Digit2:'follow',Digit3:'side',Digit4:'top'}[e.code];
  if(id||camera){e.preventDefault();if(id)$(id).click();else scene.choose(camera);}
});
new ResizeObserver(()=>{chartDirty=true;if(!root.hidden&&map)chart(streams[step]);}).observe($('chart'));
let last=0;
function animate(ms){
  const dt=clamp(ms-last,0,100);last=ms;
  if(!root.hidden&&scene){
    advance(dt);
    if(step==='drive'&&map&&playing)scene.interpolate(streams.drive[index],streams.drive[index+1],elapsed/50);
    scene.update(dt*.001,ms);
  }
  requestAnimationFrame(animate);
}
function send(result){
  if(smoke)window.chrome?.webview?.postMessage({test:'icer-window',...result});
}
const waitFrame=()=>new Promise(resolve=>requestAnimationFrame(resolve));
async function selfTest(){
  const counts={};
  const check=(ok,msg)=>{if(!ok)throw Error(msg);};
  async function test(name){
    if(name==='islands'||name==='drops'){
      $('kinds').querySelector('[data-kind="'+name+'"]').click();
      await generate(false,true);
      check($('rate').value==='10','新地图没有默认 10 倍速');
      check(streams.build.some(e=>e.stage==='try'&&e.track.length),'缺少真实试算记录');
      seek(1);seek(streams.build.length-1);
    }else load(exp.sample(name),names[name]);
    const r=await run(false);
    check(r.ok===!['rise','gap'].includes(name),'对照图未通过 '+name);
    if(r.ok){
      switchStep('drive',0,false);check($('rate').value==='1','生成倍速影响了驾驶');
      $('next').click();check(index===1,'单步异常');
      $('end').click();check(index===r.keys.length,'复跑长度不一致');
    }
    counts[name]=[streams.build.length,streams.plan.length,streams.drive.length];
  }
  $('seed').value=111372;
  for(const key of ['blue','web','narrow','thin','river','up','down','gap','rise','islands','drops'])await test(key);
  $('flat').click();check(root.hidden,'平面切换异常');
  $('return').click();check(!root.hidden,'工作台切换异常');
  const menu=new MouseEvent('contextmenu',{cancelable:true,button:2});
  world.dispatchEvent(menu);check(menu.defaultPrevented,'右键未拦截');
  const screen=params.get('screen')??'overview';
  if(screen==='build')switchStep('build',streams.build.findIndex(e=>e.trials?.some(t=>t.ok)));
  else if(screen==='plan')switchStep('plan',streams.plan.length-4);
  else if(screen==='side'){switchStep('drive',Math.floor(streams.drive.length*.45));scene.choose('side',true);}
  else if(screen==='water'){await test('up');switchStep('drive',68);scene.choose('side',true);}
  else if(screen==='narrow'){await test('narrow');switchStep('drive',18);scene.choose('side',true);}
  else switchStep('build',streams.build.length-1);
  for(let i=0;i<7;i++)await waitFrame();
  send({counts,version:asset.version,parts:Object.keys(asset.boat).length,screen,pose:scene.pose(),menu:menu.defaultPrevented});
}
async function boot(){
  show(true);controls();toggle(false);
  const b64='__THREE_GZIP__';
  const bytes=Uint8Array.from(atob(b64),c=>c.charCodeAt(0));
  const src=await new Response(new Blob([bytes]).stream().pipeThrough(new DecompressionStream('gzip'))).text();
  const url=URL.createObjectURL(new Blob([src],{type:'text/javascript'}));
  let T;
  try{T=await import(url);}finally{URL.revokeObjectURL(url);}
  if(location.protocol!=='file:'){
    const r=await fetch('mc/models.json',{cache:'no-cache'}).catch(()=>null);
    if(r?.ok)asset=await r.json();
  }
  if(!asset){
    setText('resource','等待本机资源');
    $('boot').innerHTML='<b>用本机 Minecraft 打开 3D 工作台</b><span>双击同目录的 Icer3D.cmd，或载入本机生成的原版资源包。</span><button>载入 icer-assets.json</button><input type="file" accept=".json" hidden>';
    const file=$('boot').querySelector('input');
    $('boot').querySelector('button').onclick=()=>file.click();
    asset=await new Promise(resolve=>{
      file.onchange=async()=>{
        try{
          const pack=JSON.parse(await file.files[0].text());
          if(!Object.keys(pack.files).every(k=>/^data:image\/png;base64,/.test(pack.images[k]))||!pack.boat)throw Error('需要本机生成的 icer-assets.json');
          resolve(pack);
        }catch(err){notify(err.message);file.value='';}
      };
    });
  }
  scene=await createIceScene(T,$,asset);
  setText('resource','原版资源 · '+asset.version.replace('-Fabric',''));
  controls();requestAnimationFrame(animate);
  if(smoke)await selfTest();
  else await generate(true,true);
}
globalThis.IcerWorkbench=Object.freeze({state:()=>({ready,step,index,playing,active,counts:allSteps.map(k=>streams?.[k]?.length??0),camera:scene?.pose()})});
boot().catch(error=>{
  console.error(error);setText('resource','载入失败');
  $('boot').hidden=false;$('boot').replaceChildren();
  line($('boot'),'b','工作台启动失败');line($('boot'),'span',error.message||String(error));
  send({error:error.stack||String(error)});
});
