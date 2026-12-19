// Bounded enumeration of actual vanilla inputs. This file must never call the path or key solver.
(function installCourse(root, parkour) {
  'use strict';
  const {Volume,actions,startState}=parkour;
  const {abs,min,max,floor,ceil,hypot}=Math;
  function randomSource(seed) {
    let n=seed>>>0;
    return ()=>{n=(n+0x6d2b79f5)>>>0;let x=Math.imul(n^(n>>>15),1|n);
      x^=x+Math.imul(x^(x>>>7),61|x);return ((x^(x>>>14))>>>0)/4294967296;};
  }
  const id=b=>[b.x,b.y,b.z].join(',');
  const material=r=>['ice','packed','blue'][floor(r()*3)];
  const position=(x,y,z,type)=>({x,y,z,type});
  function rectangle(x,y,z,w,d,type){
    return Array.from({length:w*d},(_,i)=>position(x+i%w,y,z+floor(i/w),type));
  }
  function replay(data,tape) {
    const field=new Volume(data.blocks,data.unknown);
    let s=startState(data.spawn), contacts=[], states=[s];
    for(const mask of tape){
      s=field.step(s,actions[mask]);
      if(!s||s.ejected||s.webbed||s.bank||s.y<field.minY-1)return null;
      const g=field.sample(s);
      if(g.kind==='dry'||g.kind==='unknown')return null;
      if(g.kind==='ice'&&s.y!==contacts.at(-1))contacts.push(s.y);
      states.push(s);
    }
    const g=field.sample(s);
    return {states,contacts,finished:(g.kind==='ice'||g.kind==='water')&&isGoal(s,data.goal)};
  }
  const isGoal=(s,g)=>Math.abs(s.y-g.y)<=(g.tolerance??1e-7)&&s.x>=g.x0&&s.x<g.x1&&s.z>=g.z0&&s.z<g.z1;
  function rotate(data,turns,mirror) {
    function transform(x,z){
      if(mirror)x=1-x;
      for(let j=0;j<turns;j++)[x,z]=[-z,x];
      return {x,z};
    }
    const g=data.goal,a=transform(g.x0,g.z0),b=transform(g.x1,g.z1);
    function turnBlock(c){
      const p=transform(c.x+.5,c.z+.5);
      const out={...c,x:floor(p.x),z:floor(p.z)};
      function box([x,z,u,v]){
        const l=transform(c.x+x,c.z+z),r=transform(c.x+u,c.z+v);
        return [min(l.x,r.x)-out.x,min(l.z,r.z)-out.z,max(l.x,r.x)-out.x,max(l.z,r.z)-out.z]
          .map(k=>min(1,max(0,k)));
      }
      if(c.box)out.box=box(c.box);
      if(c.boxes)out.boxes=c.boxes.map(box);
      if(c.flow){
        const origin=transform(0,0),flow=transform(c.flow[0],c.flow[2]);
        out.flow=[flow.x-origin.x,c.flow[1],flow.z-origin.z];
      }
      return out;
    }
    return {...data,blocks:data.blocks.map(turnBlock),
      ...(data.unknown?{unknown:data.unknown.map(turnBlock)}:{}),
      spawn:{...data.spawn,...transform(data.spawn.x,data.spawn.z),yaw:(mirror?-data.spawn.yaw:data.spawn.yaw)+turns*90},
      goal:{...g,x0:min(a.x,b.x),z0:min(a.z,b.z),x1:max(a.x,b.x),z1:max(a.z,b.z)}};
  }
  function generate({seed=1,legs=4,kind='drops',depth=2,report=null}={}){
    if(!Number.isInteger(seed)||!Number.isInteger(legs)||legs<1||legs>12||![2,3].includes(depth)||
        !['drops','islands','mixed'].includes(kind))throw Error('种子、段数或地形类型无效');
    const rng=randomSource(seed), pick=n=>floor(rng()*n);
    const stats={traces:0,placements:0,valid:0,unique:0,decoys:0,backtracks:0,hazards:0,depth};
    const emit=(event)=>{ if(report)report({...event,stats:{...stats}}); };
    if(kind==='islands')return islands(legs,depth,rng,stats,emit,!!report);
    const mirror=!!pick(2),turn=pick(4);
    const spin=(x,z)=>{
      if(mirror)x=1-x;
      for(let i=0;i<turn;i++)[x,z]=[-z,x];
      return {x,z};
    };
    const orient=p=>({...p,...spin(p.x,p.z),yaw:(mirror?-p.yaw:p.yaw)+turn*90});
    const transform=b=>{
      const p=spin(b.x+.5,b.z+.5);return {...b,x:floor(p.x),z:floor(p.z)};
    };
    const flip=i=>mirror&&i%3?i+(i%3===1?1:-1):i;
    const change=(stage,leg,rows,extra={})=>{
      if(report)emit({stage,leg,blocks:rows.map(transform),...extra});
    };
    const spawn={x:.5,y:0,z:.5,yaw:0};
    const tape=[], blocks=new Map(), pads=[];
    const put=rows=>{for(const b of rows)blocks.set(id(b),b);};
    const firstWidth=1,length=2+pick(3);
    put(rectangle(0,-1,-1,firstWidth,length+1,material(rng)));
    change('start',0,[...blocks.values()],{at:orient(spawn)});
    let goal;
    // Enumerate every combination for each depth of held actions. Place the next pad at the
    // PRE-horizontal landing position. Re-run with that pad present to catch side impacts.
    function extend(leg,s,entry){
      if(stats.backtracks>128)return false;
      const field=new Volume([...blocks.values()]);
      const choices=new Map(), hold=3+pick(3);
      const level=kind==='mixed'&&leg%2===1;
      const y=s.y;
      // Parkour is a chain of *one-wide* edges, including the spawn and finish.
      // Prefer a single landing tile. Longer alternatives use the same approach.
      const w=1, preferred=1+pick(3);
      const type=material(rng);
      const maxDrop=level?0:3;
      for(let code=0;code<9**depth;code++){
        stats.traces++;
        const inputs=Array.from({length:depth},(_,i)=>floor(code/9**i)%9);
        let a=s;
        const keys=[];
        const track=report?[orient(a)]:null, trials=[];
        let stop='试算到 45 刻';
        for(let t=0;t<45;t++){
          const input=inputs[min(depth-1,floor(t/hold))];
          const b=field.step(a,actions[input]);
          if(!b){stop='撞上方块或进入未知区';break;}
          if(b.vz<-.04||b.z<s.z-.5){stop='滑向后方';break;}
          if(b.y<y-maxDrop-1){stop='低于最低落点';break;}
          keys.push(input);
          if(report)track.push(orient(b));
          const delta=y-b.y;
          const drop=level?0:floor(delta+1e-9);
          const event=level?b.z>=entry.z+entry.d+.25:
            drop>=1&&drop<=maxDrop&&a.y>y-drop&&b.y<=y-drop+1e-9;
          if(event&&b.vz>.08){
            const top=y-drop;
            const z=level?entry.z+entry.d+1:floor(a.z+.60);
            if(z<entry.z+entry.d+(level?1:2)) {a=b;continue;}
            const left=floor(a.x)-floor(w/2);
            for(let shift=-1;shift<=1;shift++)for(let d=preferred;d<=3;d++){
              const x=left+shift;
              stats.placements++;
              const marker=[x,z,top,d].join(',');
              // Different incoming velocities can give different exits on the same pad.
              const existing=choices.get(marker);
              const pad=rectangle(x,top-1,z,w,d,type);
              const landing=new Volume(pad);
              let trial;
              if(report){
                const c=spin(x+w/2,z+d/2);
                trial={...c,y:top,w:turn%2?d:w,d:turn%2?w:d,tick:keys.length,reason:'擦边未着陆'};
                trials.push(trial);
              }
              let landed=level?b:landing.step(a,actions[input]);
              if(!landed||landed.y!==top||landing.sample(landed).kind!=='ice')continue;
              if(report)trial.reason='落地后滑出';
              // A second, independent replay below also verifies the entire approach.
              const tail=[];
              for(let j=0;j<d;j++){
                const u=landed.vz<.26?0:3;
                landed=landing.step(landed,actions[u]);
                if(!landed||landing.sample(landed).kind!=='ice'){landed=null;break;}
                tail.push(u);
              }
              if(!landed||landed.x<x||landed.x>=x+w||landed.z<z||landed.z>=z+d)continue;
              if(landed.vz<.12||abs(landed.vx)>.38||Math.cos(landed.yaw*Math.PI/180)<.25){
                if(report)trial.reason='速度或朝向不利';continue;
              }
              stats.valid++;
              if(report){trial.reason='可稳定落冰';trial.ok=true;}
              const score=abs(landed.x-x-w/2)+abs(landed.omega)*.06+abs(landed.vx)*2;
              if(existing&&existing.score<=score)continue;
              choices.set(marker,{score,pad,x,z,w,d,top,s:landed,tape:[...keys,...tail]});
            }
          }
          if(level&&event)break;
          a=b;
        }
        if(report)emit({stage:'try',leg:leg+1,code:code+1,total:9**depth,at:track.at(-1),track,
          hold,combination:inputs.map(flip),keys:keys.map(flip),trials,stop});
      }
      stats.unique+=choices.size;
      const variants=[...choices.values()];
      while(variants.length){
        const shortest=min(...variants.map(v=>v.d));
        const suitable=variants.filter(v=>v.d===shortest);
        const v=suitable[pick(suitable.length)],d=v.d;
        variants.splice(variants.indexOf(v),1);
        const g={x0:v.x,x1:v.x+w,z0:v.z,z1:v.z+d,y:v.top};
        const candidate={spawn,blocks:[...blocks.values(),...v.pad],goal:g};
        const approach=[...tape,...v.tape];
        const check=replay(candidate,approach);
        if(!check?.finished){change('reject',leg+1,v.pad,{stop:'放回整张地图后未通过'});continue;}
        // Float angle lookup and the X-first collision tie are not perfectly invariant
        // under rotation. Reject unstable exits before extending this branch.
        if(!replay(rotate(candidate,turn,mirror),approach.map(flip))?.finished){
          change('reject',leg+1,v.pad,{stop:'在实际朝向复跑时错过落点'});continue;
        }
        const oldLength=tape.length;
        put(v.pad);tape.push(...v.tape);pads.push({x:v.x,z:v.z,y:v.top,w,d});
        change('place',leg+1,v.pad,{at:orient(check.states.at(-1)),keys:v.tape.map(flip),
          track:report?check.states.slice(oldLength).map(orient):null});
        if(leg+1===legs){goal=g;return true;}
        if(extend(leg+1,check.states.at(-1),v))return true;
        stats.backtracks++;
        change('undo',leg+1,v.pad,{at:orient(s)});
        for(const b of v.pad)blocks.delete(id(b));
        tape.length=oldLength;pads.pop();
        if(stats.backtracks>128)break;
      }
      return false;
    }
    if(!extend(0,startState(spawn),{x:0,z:0,w:firstWidth,d:length}))
      throw Error('已用尽生成预算，未找到可完整回放的组合');
    // The finish is a region on the last pad. Do not put any intermediate aims in the map.
    const end=pads.at(-1);
    const runoff=rectangle(end.x,end.y-1,end.z+end.d,1,2,material(rng));
    put(runoff);
    change('finish',legs,runoff);
    const plain={version:4,spawn,blocks:[...blocks.values()],goal};
    const original=replay(plain,tape);
    if(!original?.finished)throw Error('组装后无法复跑');
    const occupied=new Set();
    for(const p of original.states)for(let x=floor(p.x-1.3);x<=floor(p.x+1.3);x++)
      for(let z=floor(p.z-1.3);z<=floor(p.z+1.3);z++)occupied.add(x+','+z);
    function distract(rows){
      const added=[];
      for(const b of rows)if(!occupied.has(b.x+','+b.z)&&!blocks.has(id(b))&&
        !blocks.has(id({...b,x:b.x-1}))&&!blocks.has(id({...b,x:b.x+1}))){
        put([b]);added.push(b);stats.decoys++;
      }
      if(added.length)change('decoy',legs,added);
    }
    for(const p of pads){
      for(const sign of [-1,1]){
        if(pick(4)===0)continue;
        const side=p.x+sign*(2+pick(3)), length=1+pick(5),stride=1+pick(2),type=material(rng);
        const bend=pick(3)-1;
        distract(Array.from({length},(_,i)=>position(side+bend*floor(i/2),p.y-1,p.z-1+i*stride,type)));
        if(!pick(4))distract([position(side,p.y,p.z+1,'block')]);
        if(!pick(3)){
          const lower=rectangle(p.x,p.y-4,p.z,1,1,material(rng)).filter(b=>!blocks.has(id(b))&&
            !blocks.has(id({...b,x:b.x-1}))&&!blocks.has(id({...b,x:b.x+1})));
          put(lower);change('lower',legs,lower);
        }
      }
    }
    const result=rotate({...plain,blocks:[...blocks.values()]},turn,mirror);
    const proof=tape.map(flip);
    // Challenge a viable flight in its final orientation. Try real post shapes
    // and webs near the trajectory. Reject any edit that breaks the full tape.
    const taken=new Set(result.blocks.map(id));
    const witness=replay(result,proof);
    if(!witness?.finished)throw Error('旋转后复跑失败');
    for(const pad of pads){
      const ref=spin(pad.x+.5,pad.z+pad.d/2);
      const candidates=[];
      const nearby=witness.states.filter(p=>abs(p.y-pad.y)<1&&hypot(p.x-ref.x,p.z-ref.z)<4);
      for(let dx=-2;dx<=2;dx++)for(let dz=-2;dz<=2;dz++){
        const x=floor(ref.x)+dx,z=floor(ref.z)+dz;
        if(taken.has(id({x,y:pad.y,z})))continue;
        const reach=min(...nearby.map(p=>max(abs(x+.5-p.x),abs(z+.5-p.z))));
        if(reach>1.95)continue;
        for(const type of ['web','bars','candles','cake']){
          const box=type==='web'?.5:type==='bars'?.0625:type==='cake'?.4375:.1875;
          if(reach<.6875+box-.04||reach>.6875+box+.65)continue;
          candidates.push({b:position(x,pad.y,z,type),rank:rng()+abs(reach-.6875-box)});
        }
      }
      candidates.sort((a,b)=>a.rank-b.rank);
      for(const {b} of candidates.slice(0,6)){
        result.blocks.push(b);
        if(replay(result,proof)?.finished){
          taken.add(id(b));stats.hazards++;
          emit({stage:'hazard',leg:legs,blocks:[b],kind:b.type});break;
        }
        result.blocks.pop();
        emit({stage:'reject',leg:legs,blocks:[b],stop:'该障碍会破坏原来的通路，已撤回。'});
      }
    }
    const check=replay(result,proof);
    if(!check?.finished)throw Error('旋转后复跑失败');
    emit({stage:'verified',leg:legs,ticks:proof.length,at:result.spawn});
    return {map:clean(result,rng),proof,stats};
  }
  // Strip construction order: a camera, a seed or the order of inserted tiles must not
  // identify a route to the driver. The volume is the only communication channel.
  function clean(data,rng){
    const a=data.blocks.slice();
    for(let i=a.length-1;i>0;i--){
      const j=floor(rng()*(i+1));[a[i],a[j]]=[a[j],a[i]];
    }
    return {...data,blocks:a};
  }
  const point=s=>({x:s.x,y:s.y,z:s.z,yaw:s.yaw});
  function islands(legs,depth,rng,stats,emit,record){
    // The same lattice begins with impassable six-block channels everywhere.
    // Enlarge individual squares, never move or set the velocity of the witness boat.
    const pitch=10,size=9,grid=new Map(),blocks=new Map(),proof=[];
    const pick=n=>floor(rng()*n),r=ceil(Math.sqrt(legs))+1;
    const index=(x,z)=>x+','+z,dirs=[[0,1],[-1,0],[0,-1],[1,0]];
    const spawn={x:.5,y:0,z:.5,yaw:pick(4)*90};
    const put=rows=>{for(const b of rows)blocks.set(id(b),b);};
    for(let i=-r;i<=r;i++)for(let j=-r;j<=r;j++){
      const x=i*pitch,z=j*pitch,type=material(rng);
      const core=rectangle(x-2,-1,z-2,4,4,type);
      const extra=rectangle(x-4,-1,z-4,size,size,type).filter(b=>!blocks.has(id(b))&&
        (b.x<x-2||b.z<z-2||b.x>=x+2||b.z>=z+2));
      grid.set(index(i,j),{i,j,x:x+.5,z:z+.5,core,extra});
      put(core);
    }
    const start=grid.get('0,0');
    emit({stage:'grid',at:spawn,leg:0,blocks:[...blocks.values()],squares:grid.size});
    put(start.extra);emit({stage:'start',at:spawn,leg:0,blocks:start.extra});
    const route=new Set([start]);
    // A different oracle from the driving search: enumerate finite pulse durations,
    // delays and steering lead. Every input is then replayed in the full world.
    function bridge(source,target,s,leg){
      const field=new Volume([...source.core,...source.extra,...target.core,...target.extra]);
      let best=null;
      const count=9**depth;
      for(let code=0;code<count;code++){
        const push=5+code%9,coast=floor(code/9)%9;
        const lead=depth===2?0:floor(code/81)-4;
        const keys=[],track=record?[point(s)]:null;
        let a=s,run=0,stop='未靠稳',success=false;
        stats.traces++;stats.placements++;
        for(let t=0;t<110;t++){
          const dx=target.x-a.x,dz=target.z-a.z,dist=hypot(dx,dz),v=hypot(a.vx,a.vz);
          if(dist<2.5&&v<.036){success=true;stop='可稳定靠岸';break;}
          const targetYaw=Math.atan2(-dx+a.vx*(18+lead),dz-a.vz*(18+lead))*180/Math.PI;
          const yaw=run>push?Math.atan2(-a.vx,a.vz)*180/Math.PI:targetYaw;
          const delta=(yaw-a.yaw-0.46*a.omega*abs(a.omega)-.4*a.omega+3780)%360-180;
          const turn=abs(delta)<.7?0:delta>0?1:2;
          const aligned=Math.cos((targetYaw-a.yaw)*Math.PI/180)>.982&&abs(a.omega)<3;
          let mask;
          if(!run&&!aligned)mask=(turn&&t%2?6:3)+turn;
          else {run++;mask=(run<=push?0:run<=push+coast?3:6)+turn;}
          keys.push(mask); a=field.step(a,actions[mask]);
          if(!a||field.sample(a).kind!=='ice'){stop='落进间隔';break;}
          if(record)track.push(point(a));
          if(run>push+coast&&v<.007){stop='速度不足或冲过岛心';break;}
        }
        if(record)emit({stage:'try',leg,code:code+1,total:count,keys,track,at:track.at(-1),stop,
          trials:[{x:target.x,y:0,z:target.z,w:size,d:size,ok:success,reason:stop}],push,coast,lead});
        if(!success)continue;
        stats.valid++;
        const score=hypot(target.x-a.x,target.z-a.z)+12*hypot(a.vx,a.vz)+.1*abs(a.omega);
        if(!best||score<best.score)best={score,a,keys,track};
      }
      if(best)stats.unique++;
      return best;
    }
    let last;
    function grow(here,s,leg){
      const choices=dirs.map(([dx,dz])=>grid.get(index(here.i+dx,here.j+dz)))
        .filter(p=>p&&!route.has(p)).map(p=>({p,score:rng()+.18*hypot(p.i,p.j)-
          [...route].filter(q=>abs(q.i-p.i)+abs(q.j-p.j)===1).length}));
      choices.sort((a,b)=>b.score-a.score);
      for(const {p} of choices){
        emit({stage:'shorten',leg,at:point(s),blocks:p.extra});
        const option=bridge(here,p,s,leg);
        if(option){
          const old=proof.length;
          proof.push(...option.keys);route.add(p);put(p.extra);
          emit({stage:'place',leg,at:point(option.a),blocks:[],track:option.track,keys:option.keys});
          if(leg===legs){last=p;return true;}
          if(grow(p,option.a,leg+1))return true;
          proof.length=old;route.delete(p);for(const b of p.extra)blocks.delete(id(b));
        }
        stats.backtracks++;
        emit({stage:'undo',leg,at:point(s),blocks:p.extra});
        if(stats.backtracks>12)return false;
      }
      return false;
    }
    if(!grow(start,startState(spawn),1))throw Error('未能用真实按键连通目标，已停止生成');
    for(const c of grid.values())if(!route.has(c)&&rng()<.42){
      stats.decoys+=c.extra.length;put(c.extra);
      emit({stage:'decoy',leg:legs,blocks:c.extra});
    }
    const goal={x0:last.x-3.5,x1:last.x+3.5,z0:last.z-3.5,z1:last.z+3.5,y:0};
    const map=clean({version:4,spawn,goal,blocks:[...blocks.values()]},rng);
    if(!replay(map,proof)?.finished)throw Error('整片岛群的按键复跑失败');
    emit({stage:'verified',leg:legs,ticks:proof.length,at:spawn});
    return {map,proof,stats};
  }
  root.IcerCourse=Object.freeze({generate,replay,isGoal,rotate,installCourse});
})(globalThis,globalThis.IcerParkour);
