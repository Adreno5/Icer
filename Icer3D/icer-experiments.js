// Worker boundaries are deliberately one-way. Only map geometry enters a driving worker.
(function installExperiments(root,physics) {
  'use strict';
  const {actions,startState}=physics;
  const labels=actions.map(k=>['w','a','s','d'].filter(c=>k[c]).join('').toUpperCase()||'松开');
  const profiles=[{profile:0,width:48},{profile:1,width:48},{profile:2,width:104},{profile:3,width:200}];
  function terrain(data){
    const {spawn:{x,y,z,yaw},goal:{x0,x1,z0,z1,y:height,tolerance},blocks,unknown}=data;
    const map={version:data.version,spawn:{x,y,z,yaw},goal:{x0,x1,z0,z1,y:height},blocks:blocks.map(b=>{
      const out={x:b.x,y:b.y,z:b.z,type:b.type};
      for(const k of ['flow','height','box','boxes'])if(b[k]!=null)out[k]=b[k];
      return out;
    })};
    if(tolerance!=null)map.goal.tolerance=tolerance;
    if(unknown)map.unknown=unknown.map(({x,z})=>({x,z}));
    map.blocks.sort((a,b)=>a.x-b.x||a.z-b.z||a.y-b.y);
    return map;
  }
  function sample(kind) {
    const blocks=[],spawn={x:.5,y:0,z:.5,yaw:0};
    const band=(from,to,y,type,extra={},r=2)=>{
      for(let x=-r;x<=r;x++)for(let z=from;z<to;z++)blocks.push({x,y,z,type,...extra});
    };
    // One-tile-wide parkour with same-level gaps, offset lanes, corners and drops.
    // Built from the screenshot-style narrow courses: hull rim support is required at
    // every tick, while the centre may overhang or briefly cross a gap.
    if(kind==='thin'){
      const seen=new Set();
      const add=(x,z,top,type='blue')=>{
        const k=[x,top,z].join(','); if(seen.has(k))return; seen.add(k);
        blocks.push({x,y:top-1,z,type});
      };
      const lane=(cells,top,type='blue')=>cells.forEach(([x,z])=>add(x,z,top,type));
      lane(Array.from({length:5},(_,i)=>[0,i]),0);                 // start strip
      lane(Array.from({length:4},(_,i)=>[1,6+i]),0);               // 1-block gap, offset +1
      lane([[2,9],[3,9]],0,'packed');
      lane(Array.from({length:5},(_,i)=>[4+i,9]),0,'packed');       // narrow right turn
      lane(Array.from({length:5},(_,i)=>[10+i,9]),0);               // 1-block gap
      lane([[15,9],[15,10],[15,11]],0,'ice');                       // narrow turn down
      lane(Array.from({length:6},(_,i)=>[16,13+i]),-2,'blue');      // drop 2, offset +1
      lane(Array.from({length:4},(_,i)=>[16,20+i]),-2,'packed');    // 1-block gap
      lane(Array.from({length:7},(_,i)=>[14,25+i]),-4,'blue');      // drop 2, offset -2
      lane(Array.from({length:4},(_,i)=>[14,33+i]),-4,'blue');      // 1-block gap, finish
      return {version:4,blocks,spawn,goal:{x0:14,x1:15,z0:35,z1:37,y:-4}};
    }
    let y=0,end=18;
    if(kind==='narrow'){
      band(-3,25,-1,'blue',{},0);
      for(const [z,type] of [[3,'candles'],[5,'bars'],[8,'bars'],[10,'cake']])
        blocks.push({x:0,y:0,z,type});
      for(const x of [-2,2])for(let z=0;z<22;z++)blocks.push({x,y:-5,z,type:'packed'});
    }else if(kind==='web'){
      band(-4,56,-1,'packed');
      for(const [x,z] of [[0,17],[-1,17],[1,34],[0,34]])blocks.push({x,y:0,z,type:'web'});
      end=48;
    }else if(kind==='blue'){
      for(let x=-5;x<=5;x++)for(let z=-4;z<68;z++)
        blocks.push({x,y:-1,z,type:x>=1&&x<=4&&z>=4?'blue':'packed'});
      end=60;
    }else if(kind==='river'){
      band(-3,4,-1,'blue');
      band(4,11,-3,'water');
      band(11,16,-3,'flow',{flow:[.4,0,.8]});
      band(16,25,-3,'water');
      y=-2.48;
    }else if(kind==='up'||kind==='down'){
      spawn.y=-.48;
      band(-3,4,-2,kind==='up'?'soul':'magma');
      band(-3,4,-1,kind);
      y=kind==='up'?2:-.48;
      if(kind==='up')band(4,14,y-1,'packed');
      else band(4,14,-1,'water');
      end=9;
    }else{
      band(-3,3,-1,'ice');
      y=kind==='rise'?1:0;
      band(kind==='rise'?3:10,18,y-1,'blue');
      end=14;
    }
    return {version:4,blocks,spawn,goal:{x0:-1.5,x1:2.5,z0:end-1,z1:end+2,y,tolerance:y%1?.48:0}};
  }
  function replay(map,keys,from){
    const field=root.IcerDriver.validate(map);
    const frames=[];
    let s=from??startState(map.spawn),phase=[0,0];
    for(let t=0;t<=keys.length;t++){
      const mask=t?keys[t-1]:3,k=actions[mask];
      if(t){
        if(!k)throw Error('无效的驾驶按键');
        s=field.step(s,k);
        if(!s||s.ejected)throw Error('复跑碰到未知区或乘客离船');
        if(s.webbed||s.bank)throw Error(s.webbed?'船身擦到蜘蛛网':'船心滑上了同高地面');
        phase=[k.d&&!k.a||k.w,k.a&&!k.d||k.w].map((active,i)=>active?phase[i]+Math.PI/8:0);
      }
      const g=field.sample(s);
      if(['dry','unknown'].includes(g.kind))throw Error('复跑离开可行驶区域');
      frames.push({stage:'drive',mask,at:s,phase,kind:g.kind,bubble:g.bubble,
        focus:root.IcerDriver.focus(field,s),speed:20*Math.hypot(s.vx,s.vz)});
    }
    if(!root.IcerDriver.finish(s,map.goal,field.sample(s)))throw Error('按键复跑没有抵达终点');
    return frames;
  }
  // The witness is consumed in the generation worker. Never export the input tape.
  function build(options,report){
    const {map,stats}=root.IcerCourse.generate({...options,report});
    return {map:terrain(map),stats};
  }
  function runWorker(){
    self.onmessage=({data})=>{
      let events=[];
      const flush=()=>{if(events.length){postMessage({events});events=[];}};
      const report=data.trace?e=>{
        if(e.track){
          const pts=new Float64Array(e.track.length*3);
          e.track.forEach((p,i)=>{pts[3*i]=p.x;pts[3*i+1]=p.y;pts[3*i+2]=p.z;});
          e.track=pts;
        }
        if(e.keys)e.keys=Uint8Array.from(e.keys);
        events.push(e);
        if(events.length>=48||e.stage!=='try'&&e.stage!=='expand')flush();
      }:null;
      try{
        const start=performance.now();
        const result=data.build?build(data.build,report):
          root.IcerDriver.solve(data.map,{...profiles[data.profile],report,from:data.from});
        flush();
        postMessage({result,ms:performance.now()-start});
      }catch(e){flush();postMessage({error:e.message||String(e)});}
    };
  }
  root.IcerExperiments=Object.freeze({terrain,sample,replay,build,labels,profiles,runWorker,installExperiments});
})(globalThis,globalThis.IcerParkour);
