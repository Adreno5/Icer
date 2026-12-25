// Icer 3D. Nothing from the generator is imported here. The worker gets a shuffled
// voxel field, spawn and finish only. Hints order the search. Only physical ticks count.
(function installDriver(root,physics){
  'use strict';
  const {Volume,startState,actions,H}=physics;
  const {min,max,abs,hypot,sqrt,round,ceil,floor}=Math;
  const coord=p=>({x:p.x,y:p.y,z:p.z});
  const distance=(a,b)=>hypot(a.x-b.x,a.z-b.z);
  const wrap=a=>a-360*floor((a+180)/360);
  function finish(s,g,contact){
    return !!s&&!s.ejected&&!s.webbed&&!s.bank&&(contact.kind==='ice'||contact.kind==='water')&&
      abs(s.y-g.y)<=(g.tolerance??1e-7)&&s.x>=g.x0&&s.x<g.x1&&s.z>=g.z0&&s.z<g.z1;
  }
  function validate(data){
    const {spawn:s,goal:g,blocks,unknown}=data??{};
    if(data.version!==4||!s||!g||![s.x,s.y,s.z,s.yaw,g.x0,g.x1,g.z0,g.z1,g.y,g.tolerance??0]
      .every(v=>Number.isFinite(v)&&abs(v)<=100001)||g.x1<=g.x0||g.z1<=g.z0||
      (g.tolerance??0)<0||(g.tolerance??0)>1)throw Error('起点或终点范围无效');
    const field=new Volume(blocks,unknown);
    if(!blocks.length||!field.clear(s,s,s.y)||field.sample(s).kind==='unknown')throw Error('船位被挡住或没有地形');
    return field;
  }
  class Heap {
    list=[];
    push(p){
      const a=this.list;
      let i=a.length;
      while(i>0){
        const k=(i-1)>>1;
        if(a[k][0]<=p[0])break;
        a[i]=a[k];i=k;
      }
      a[i]=p;
    }
    pop(){
      const a=this.list,first=a[0],p=a.pop();
      if(a.length){
        let i=0;
        while(i*2+1<a.length){
          let k=i*2+1;
          if(k+1<a.length&&a[k+1][0]<a[k][0])k++;
          if(a[k][0]>=p[0])break;
          a[i]=a[k];i=k;
        }
        a[i]=p;
      }
      return first;
    }
  }
  // Reverse shortest paths on exposed surfaces. Directed drops can never be traversed
  // upwards by the movement search. A bubble is the only powered vertical proposal.
  function guidance(field,goal,report,profile,penalty=null){
    const nodes=[],levels=new Map(),heap=new Heap();
    const group=(x,z)=>floor(x/8)*262144+floor(z/8);
    const buckets=new Map();
    const target={x:(goal.x0+goal.x1)/2,y:goal.y,z:(goal.z0+goal.z1)/2};
    const all=field.blocks.slice().sort((a,b)=>a.y-b.y||a.x-b.x||a.z-b.z);
    for(const c of all){
      if(!c.ice&&!c.water||c.water&&field.cell(c.x,c.y+1,c.z)?.water)continue;
      const y=c.water?field.level(c)-.36:c.top;
      const cx=c.x+.5,cz=c.z+.5;
      c.nodes=[];
      function offer(x,z){
        if(c.nodes.some(p=>p.x===x&&p.z===z))return;
        const p={x,z,y,c,cost:Infinity,next:null,id:nodes.length};
        if(!field.clear(p,p,y))return;
        if(c.ice&&field.sample(p).kind!=='ice')return;
        nodes.push(p);c.nodes.push(p);
        if(!levels.has(y))levels.set(y,[]);
        levels.get(y).push(p);
        const k=group(p.x,p.z);
        if(!buckets.has(k))buckets.set(k,[]);
        buckets.get(k).push(p);
        if(c.x<goal.x1&&c.x+1>goal.x0&&c.z<goal.z1&&c.z+1>goal.z0&&
            abs(y-goal.y)<=max(c.water?.65:1e-7,goal.tolerance??0)){
          p.cost=distance(p,target)*.15;heap.push([p.cost,p]);p.end=true;
        }
      }
      offer(cx,cz);
      if(!c.nodes.length){
        // A block centre under a post is blocked, yet the hull may have room on
        // either side. Keep both alternatives even if only a sliver is supported.
        const boxes=field.boxes(cx,cz,cx,cz,y,y+physics.HEIGHT)??[];
        for(const b of boxes){
          const xs=[b.loX-H-min(.125,max(0,(b.loX-c.x)/2)),b.hiX+H+min(.125,max(0,(c.x+1-b.hiX)/2))];
          const zs=[b.loZ-H-min(.125,max(0,(b.loZ-c.z)/2)),b.hiZ+H+min(.125,max(0,(c.z+1-b.hiZ)/2))];
          for(const x of xs)if(abs(x-cx)<.5+H){
            offer(x,cz);
            for(const z of zs)if(abs(z-cz)<.5+H)offer(x,z);
          }
          for(const z of zs)if(abs(z-cz)<.5+H)offer(cx,z);
        }
        for(const [dx,dz] of [[1,0],[-1,0],[0,1],[0,-1],[1,1],[-1,-1],[-1,1],[1,-1]])
          offer(cx+.32*dx,cz+.32*dz);
      }
    }
    const dirs=[[1,0],[-1,0],[0,1],[0,-1]];
    for(const p of nodes){
      const c=p.c;
      p.edge=dirs.some(([dx,dz])=>!field.cell(c.x+dx,c.y,c.z+dz)?.nodes?.length);
    }
    // Two disjoint tiles can support the same boat at a diagonal corner.
    // The line between centres need not be clear: try crossing their common
    // footprint through the middle and the four inner corners. Each half of
    // the dogleg stays inside a single convex support region.
    function rimLink(a,b){
      if(!a.c.ice||!b.c.ice||a.c===b.c)return null;
      const lx=max(a.c.x,b.c.x)-H,hx=min(a.c.x,b.c.x)+1+H;
      const lz=max(a.c.z,b.c.z)-H,hz=min(a.c.z,b.c.z)+1+H;
      if(lx>=hx||lz>=hz)return null;
      function half(p,m){
        if(field.clear(p,m,p.y))return [];
        for(const q of [{x:m.x,z:p.z,y:p.y},{x:p.x,z:m.z,y:p.y}]){
          if(field.clear(p,q,p.y)&&field.clear(q,m,p.y))return [q];
        }
        return null;
      }
      for(const [u,v] of [[.5,.5],[.1,.1],[.9,.9],[.1,.9],[.9,.1]]){
        const m={x:lx+(hx-lx)*u,z:lz+(hz-lz)*v,y:a.y};
        if(!field.clear(m,m,m.y))continue;
        const left=half(a,m);
        if(!left)continue;
        const right=half(b,m);
        if(right)return [...left,m,...right];
      }
      return null;
    }
    // A same-level gap of two cells leaves a short unsupported window. The boat
    // crosses it in a single tick when its speed beats that window and the hull
    // stays supported at both tick boundaries. Only offer such an edge when a
    // straight same-height runway behind the launch node can build that speed.
    function gapLink(a,b){
      if(!a.c.ice||!b.c.ice)return null;
      const dx=b.x-a.x,dz=b.z-a.z;
      if(abs(dx)>1e-6&&abs(dz)>1e-6)return null;
      const span=abs(dx)+abs(dz),window=span-(1+2*H);
      if(window<=0||window>1.75)return null;
      const sx=dx>0?1:dx<0?-1:0,sz=dz>0?1:dz<0?-1:0;
      let run=0;
      for(let s=.5;s<=16;s+=.5){
        const p={x:a.x-sx*s,y:a.y,z:a.z-sz*s};
        if(!field.clear(p,p,a.y)||field.sample(p).kind!=='ice')break;
        run=s;
      }
      if(!run)return null;
      const f=a.c.friction??.98;
      let v=0,d=0;
      for(let t=0;t<400&&d<run;t++){v=v*f+.04;d+=v;}
      if(v<window+.2)return null;
      return 1+3*window;
    }
    let visited=0,front=[];
    while(heap.list.length&&visited<120000){
      const [cost,b]=heap.pop();
      if(cost!==b.cost)continue;
      visited++;
      if(report){
        front.push(coord(b));
        if(front.length===48){report({stage:'flood',front,visited});front=[];}
      }
      const link=(a,gapOnly=false)=>{
        if(a===b||a.cost<=cost)return;
        const d=distance(a,b),drop=a.y-b.y;
        let extra=penalty?.get(a.c)??0,via=null;
        if(abs(drop)<1e-6){
          if(d>1.6){
            const mid={x:(a.x+b.x)/2,y:a.y,z:(a.z+b.z)/2};
            const air=field.sample(mid).kind==='air';
            if(gapOnly&&!air)return;
            if(air&&!(via=rimLink(a,b))){
              const gap=gapLink(a,b);
              if(gap==null)return;
              extra+=gap;
            }else extra+=.25;
          }
        }else if(drop<0){
          if(a.c.bubble===1&&drop>=-5&&d<9)extra+=5;
          else if((a.c.water||b.c.water)&&drop>-.9&&d<=2.5)extra+=.5;
          else return;
        }else if(drop<1&&d<2.5&&(a.c.water||b.c.water)){
          extra+=.25;
        }else{
          if(!a.edge||drop>32||d>min(18,3+3.3*sqrt(drop+1)))return;
          extra+=.5+drop*.12+.18*max(0,d-2)**2/sqrt(drop);
        }
        if(a.c.bubble<0)extra+=1;
        if(b.next){
          const u=b.next.x-b.x,v=b.next.z-b.z;
          extra+=(profile===1?.2:.65)*(1-((b.x-a.x)*u+(b.z-a.z)*v)/max(1e-6,d*hypot(u,v)));
        }
        const drag=a.c.ice?18*max(0,.989-max(.98,a.friction??=field.sample(a).friction)):0;
        const next=cost+d*(1+drag)+extra+.08*(a.edge?1:0);
        if(next>=a.cost)return;
        let price=next;
        if(!via&&!field.clear(a,b,max(a.y,b.y))){
          // A diagonal at the launch height can cross a web or side wall
          // which the descending boat passes underneath or beyond. This is
          // a proposal only. resolve() still checks the full tick sequence.
          if(drop===0){
            via=rimLink(a,b);
            if(!via)return;
          }else{
            if(drop<0||d<1.6||field.unknown.size)return;
            price+=3;
          }
        }
        if(via){
          let last=a;
          for(const m of via){price+=distance(last,m);last=m;}
          price+=distance(last,b)-d+.25;
        }
        if(price>=a.cost)return;
        a.cost=price;a.next=b;a.via=via;heap.push([price,a]);
      };
      const c=b.c;
      for(let x=c.x-2;x<=c.x+2;x++)for(let z=c.z-2;z<=c.z+2;z++){
        const arr=field.cell(x,c.y,z)?.nodes;
        if(arr)for(const a of arr)link(a);
      }
      // A two-cell gap puts the launch and landing tiles three columns apart;
      // only an open gap may use this wider reach.
      for(const [dx,dz] of [[3,0],[-3,0],[0,3],[0,-3]]){
        const arr=field.cell(c.x+dx,c.y,c.z+dz)?.nodes;
        if(arr)for(const a of arr)link(a,true);
      }
      if(levels.size>1){
        for(let i=floor((b.x-18)/8);i<=floor((b.x+18)/8);i++)
          for(let j=floor((b.z-18)/8);j<=floor((b.z+18)/8);j++){
            const group=buckets.get(i*262144+j);
            if(group)for(const a of group)if(a.c.y!==b.c.y)link(a);
          }
      }
    }
    if(report){
      if(front.length)report({stage:'flood',front,visited});
      const dead=nodes.filter(p=>p.cost===Infinity).map(coord);
      for(let i=0;i<dead.length;i+=120)report({stage:'dead',front:dead.slice(i,i+120),visited});
    }
    for(const p of nodes){
      let ahead=p;
      for(let i=0;i<10&&ahead.next&&distance(ahead,p)<5;i++)ahead=ahead.next;
      p.ahead=ahead;
      let edge=p;
      while(edge.next&&edge.next.y===p.y&&distance(p,edge)<10)edge=edge.next;
      p.lip=edge;
    }
    function nearest(s){
      const x=floor(s.x),z=floor(s.z),y=floor(s.y+.001);
      let winner=null,best=Infinity;
      for(let i=x-1;i<=x+1;i++)for(let j=z-1;j<=z+1;j++){
        if(abs(s.x-i-.5)>=.5+H||abs(s.z-j-.5)>=.5+H)continue;
        for(let k=y-1;k<=(field.hasWater?y:y-1);k++){
          const arr=field.cell(i,k,j)?.nodes;
          if(arr)for(const a of arr){
            if(!Number.isFinite(a.cost)||abs(s.y-a.y)>(a.c.water?1.1:.001))continue;
            const d=(a.x-s.x)**2+(a.z-s.z)**2;
            if(d<best){winner=a;best=d;}
          }
        }
      }
      return winner;
    }
    return {nearest,nodes,levels,target,visited,unfinished:!!heap.list.length};
  }
  function focus(field,s){
    const g=field.sample(s);
    if(g.kind!=='ice')return 1;
    const speed=hypot(s.vx,s.vz);
    const nx=speed>.02?s.vz/speed:Math.cos(s.yaw*Math.PI/180);
    const nz=speed>.02?-s.vx/speed:Math.sin(s.yaw*Math.PI/180);
    let room=0;
    outer:for(let d=0;d<=8;d+=.25){
      for(const sign of [-1,1]){
        const x=s.x+sign*d*nx,z=s.z+sign*d*nz;
        if(!field.clear({x,z},{x,z},s.y))break outer;
        for(let i=floor(x-H);i<ceil(x+H);i++)for(let j=floor(z-H);j<ceil(z+H);j++)
          if(!field.cell(i,s.y-1,j)?.ice)break outer;
      }
      room=d;
    }
    return 1/(1+4*max(0,room-1.5));
  }
  function guideFocus(field,p){
    if(p.focus!=null)return p.focus;
    if(!p.c.ice||p.edge||p.lip.next&&distance(p,p.lip)<4)return p.focus=1;
    return p.focus=focus(field,{x:p.x,y:p.y,z:p.z,vx:p.ahead.x-p.x,vz:p.ahead.z-p.z,yaw:0});
  }
  function pathOf(n){
    const out=[];
    while(n&&n.parent){for(let i=0;i<n.count;i++)out.push(n.mask);n=n.parent;}
    return out.reverse();
  }
  function solve(data,{profile=0,width=56,ticks=700,report=null,from=null}={}){
    const field=validate(data),start=from??startState(data.spawn),goal=data.goal;
    let graph=guidance(field,goal,report,profile);
    let origin=graph.nearest(start);
    const stats={visited:graph.visited,checks:0,pruned:0,depth:0,profile,rewinds:0,probes:0,landedProbes:0};
    const failure=reason=>({ok:false,reason,stats,keys:[]});
    if(finish(start,goal,field.sample(start)))return {ok:true,stats,keys:[],route:[coord(start)]};
    if(!origin){
      if(field.sample(start).kind==='air'){
        let best=Infinity;
        for(const p of graph.nodes)if(p.cost<Infinity&&p.y<start.y){
          const score=distance(start,p)+abs(start.y-p.y);
          if(score<best){origin=p;best=score;}
        }
      }
      if(!origin)return failure(graph.unfinished?'搜索达到上限':'没有连通终点的候选面');
    }
    function guideLine(p){
      const line=[];
      for(;p;p=p.next){
        line.push(coord(p));
        if(p.via)line.push(...p.via);
      }
      return line;
    }
    let route=guideLine(origin);
    if(report)report({stage:'guide',route,visited:stats.visited});
    const canClimb=field.blocks.some(c=>c.bubble>0);
    const minHeight=canClimb?field.minY-.5:goal.y-(field.hasWater?7:.001);
    // Profile 3 is the speed-first precise mode: fine stride, a stronger forward
    // reward and launch probes before any rewind. Profile 2 stays the safe fallback.
    const fast=profile===3;
    const precise=profile===2||fast;
    let stride=precise?2:3;
    // A late retry keeps more launch velocity. Aiming directly at pad centres
    // can otherwise prune the only approach that clears two short pads in a row.
    const momentumRetry=5;
    let beam=[{s:start,p:origin,air:0,score:0,wait:0}],stagnation=0,best=Infinity;
    let landings=graph.nodes.filter(p=>p.cost<Infinity&&p.y>=minHeight);
    // Landing time on the descending half of the trajectory. A positive impulse
    // can only come from the observed state or the water simulation.
    const fall=(s,y)=>{
      const b=s.vy-.02, disc=b*b+.08*(s.y-y);
      return disc<0||s.y<y&&b<=0?0:max(1,ceil((b+sqrt(disc))/.04-1e-9));
    };
    // Distinct contact points are useful even for the exact same in-flight state.
    // Test the pre-horizontal footprint, and use the sum of damped impulses as a
    // reach bound. At landing the last stroke can no longer change support.
    const failures=new Map();
    function discouraged(p){return failures.get(p.c)??0;}
    function landingOptions(s){
      const options=[],drag=Math.fround(.9),reach=new Map();
      for(const q of landings){
        if(abs(q.x-s.x)>24||abs(q.z-s.z)>24||q.y<s.y-32)continue;
        let r=reach.get(q.y);
        if(!r){
          const n=fall(s,q.y);
          const drift=drag*(1-drag**max(0,n-1))/(1-drag);
          r={n,x:s.x+s.vx*drift,z:s.z+s.vz*drift,
            radius:.04*max(0,n-1-drift)/(1-drag)};
          reach.set(q.y,r);
        }
        if(!r.n)continue;
        const dx=abs(q.c.x+.5-r.x),dz=abs(q.c.z+.5-r.z);
        const error=Math.hypot(max(0,dx-H-.5),max(0,dz-H-.5));
        if(error>r.radius+1e-5&&!q.c.water)continue;
        const score=q.cost+distance(s,q)+2*error+.9*hypot(dx,dz)+r.n*.1+discouraged(q);
        options.push({q,score});
      }
      options.sort((a,b)=>a.score-b.score);
      const out=[];
      for(const {q} of options){
        if(out.every(a=>q.y!==a.y||distance(a,q)>=2))out.push(q);
        if(out.length===4)break;
      }
      return out;
    }
    function evaluate(parent,s,g,count,mask,aimPad){
      const ice=g.kind==='ice',wet=g.kind==='water',air=g.kind==='air';
      let p=air?parent.p:graph.nearest(s);
      let cost,aim,miss=0;
      const speed=hypot(s.vx,s.vz);
      if(air){
        const edge=parent.p.lip;
        if(aimPad)p=aimPad;
        else if(!parent.air&&edge.next&&edge.next.y<s.y)p=edge.next;
        if(!aimPad&&(s.y<p.y-1e-6||p.y>=s.y&&s.vy<=0||parent.air===0)){
          // Choose among *all* lower cells within the inertial reach envelope, not only
          // the next point on a line. A failed choice can switch branches during flight.
          let nearest=Infinity,choice=null;
          for(const q of landings){
            if(q.y>=s.y-.00001&&s.vy<=.02||q.y<s.y-32||abs(q.x-s.x)>20||abs(q.z-s.z)>20)continue;
            const n=fall(s,q.y);
            if(!n)continue;
            const drift=9*(1-.9**max(0,n-1));
            const dx=q.x-s.x-s.vx*drift,dz=q.z-s.z-s.vz*drift;
            const d2=dx*dx+dz*dz;
            if(d2>(1.8+.02*n*(n+1))**2)continue;
            const price=q.cost+3.5*sqrt(d2)+n*.19;
            if(price<nearest){nearest=price;choice=q;}
          }
          if(!choice)return null;
          p=choice;
        }
        const n=fall(s,p.y);
        if(!n)return null;
        const free=9*(1-.9**max(0,n-1));
        miss=hypot(s.x+s.vx*free-p.x,s.z+s.vz*free-p.z);
        if(miss>2+.02*n*(n+1))return null;
        aim=p;
        cost=p.cost+distance(p,s)+(precise?.035:.18)*n;
      }else{
        if(!p)return null;
        aim=p.ahead;
        const dest=p.next??graph.target;
        const dx=dest.x-p.x,dz=dest.z-p.z,d=hypot(dx,dz)||1;
        cost=p.cost-((s.x-p.x)*dx+(s.z-p.z)*dz)/d;
        if(p.end)cost=distance(s,graph.target);
      }
      const balanced=profile!==1&&!fast&&stats.rewinds<momentumRetry;
      const speedLead=fast?8:balanced?8:5;
      const dx=aim.x-s.x,dz=aim.z-s.z,r=max(.001,hypot(dx,dz));
      const along=(dx*s.vx+dz*s.vz)/r,cross=(dx*s.vz-dz*s.vx)/r;
      const bow=(s.yaw+4*s.omega)*Math.PI/180;
      const free=air?min(6,2+max(0,s.y-p.y)*2):speedLead;
      let ux=dx-s.vx*free,uz=dz-s.vz*free;
      let brake=0;
      if(ice&&p.lip.next&&p.lip.next.y<p.y){
        const lip=p.lip,drop=lip.y-lip.next.y;
        const n=ceil(sqrt(50*drop+.25)-.5);
        const want=max(.12,(distance(lip,lip.next)-.95)/max(1,9*(1-.9**(n-1))));
        const limit=sqrt(want*want+.052*distance(s,lip));
        brake=max(0,speed-limit);
        if(distance(s,lip)<2.3){
          ux=dx/r*want-s.vx;uz=dz/r*want-s.vz;
        }
      }
      const steer=(-Math.sin(bow)*ux+Math.cos(bow)*uz)/sqrt(.08+ux*ux+uz*uz);
      const spin=s.omega*s.omega;
      const tracking=ice?Math.sqrt(max(guideFocus(field,p),guideFocus(field,p.ahead))):1;
      let score=cost+miss*(balanced?1.85:1.15)-steer*(air?.38:1.05)+.006*spin+
        tracking*(balanced?2.5:1.15)*abs(cross)-(fast?5:balanced?2.4:3.6)*along+
        (balanced?6:3)*brake+14*brake*brake;
      if(wet&&g.bubble<0)score+=2+(60-s.bubbleTime)*.05;
      if(wet&&g.bubble>0&&p.next?.y>p.y+.9&&s.bubbleTime){
        // Stay in contact until the pulse. Penalise drifting out of the column
        // or under a shelf before the hull has cleared its upper surface.
        const t=min(9,s.bubbleTime),drift=9*(1-.9**t);
        const a={x:s.x+s.vx*drift,z:s.z+s.vz*drift,y:s.y};
        const predicted=field.sample(a);
        const roof=field.boxes(a.x,a.z,a.x,a.z,a.y,a.y+physics.HEIGHT+p.next.y-p.y);
        score+=speed*(s.bubbleTime>6?14:4)+(predicted.bubble>0?0:16)+
          (roof?.length===0?0:18)-.18*(60-s.bubbleTime);
      }
      if(precise) {
        if(air&&balanced)score-=min(1.35,miss)*1.3;
        score+=discouraged(p);
        // Prefer a real exit velocity over hovering at the edge of a drop.
        if(ice&&p.lip.next&&p.lip.next.y<p.y){
          const lip=p.lip,destination=lip.next;
          const t=ceil(sqrt(50*(p.y-destination.y)+.25)-.5);
          const stay=9*(1-.9**(t-1)),next=distance(s,destination);
          const forward=((destination.x-s.x)*s.vx+(destination.z-s.z)*s.vz)/max(.01,next);
          const shortage=next-1.18-stay*forward-.4*(t-1-stay);
          score+=max(0,shortage-1.5*distance(s,lip))*1.5;
        }
      }
      return {parent,s,p,count,mask,air:air?parent.air+count:0,score,cost};
    }
    // The last supported tick depends on the exact crossing of the lip.
    // Two approaches with almost identical speeds may get a different
    // number of strokes on ice. Preserve a few complete launch attempts
    // until *after* touchdown instead of pruning their slow first strokes.
    const launches=new Map(),probed=new Set();
    function probeLaunch(parent,t){
      const {s,p}=parent,lip=p.lip,next=lip.next;
      if(parent.air||!p.c.ice||!next||next.y>=p.y||probed.has(lip.id)||
          distance(s,lip)>10||hypot(s.vx,s.vz)>.55)return;
      probed.add(lip.id);
      const airTicks=fall({...s,vy:0},next.y);
      const delay=min(16,airTicks+2),limit=min(56,ticks-t);
      for(let pulse=0;pulse<actions.length;pulse++){
        let before=s;
        for(let n=pulse?1:0;n<=(pulse?delay:0);n++){
          if(n){
            before=field.step(before,actions[pulse]);stats.checks++;
            if(!before||before.bank||before.webbed||before.ejected||field.sample(before).kind!=='ice')break;
          }
          stats.probes++;
          const lead=n?{parent,s:before,mask:pulse,count:n,p,air:0}:parent;
          let at=before;
          for(let j=n+1;j<=limit;j++){
            at=field.step(at,actions[0]);stats.checks++;
            if(!at||at.webbed||at.bank||at.ejected||at.y<minHeight)break;
            const g=field.sample(at);
            if(g.kind==='air')continue;
            if(g.kind!=='ice')break;
            if(finish(at,goal,g)){
              const due=t+ceil(j/stride)*stride;
              const winner={parent:lead,s:at,mask:0,count:j-n,finished:true};
              const queue=launches.get(due)??[];
              queue.push(winner);launches.set(due,queue);
              break;
            }
            if(at.y>=s.y)continue;
            if(j%stride)continue;
            const child=evaluate(lead,at,g,j-n,0);
            if(child){
              stats.landedProbes++;
              let queue=launches.get(t+j);
              if(!queue)launches.set(t+j,queue=[]);
              queue.push(child);
            }
            break;
          }
        }
      }
    }
    const saved=[],initialWidth=width;
    let furthest=beam[0],minCost=Infinity;
    function rewind(t){
      if(!precise||stats.rewinds>momentumRetry||t<=stride||!saved.length)return null;
      // A failed landing can be caused by an earlier turn or the launch speed.
      // Restore a *simulated* frontier, never a different physical start state.
      const target=max(0,t-stagnation-([22,54][stats.rewinds]??t));
      let stopped=furthest;
      while(stopped.air&&stopped.parent)stopped=stopped.parent;
      const blocked=stopped.p;
      if(blocked&&!blocked.end&&blocked.c!==origin.c)failures.set(blocked.c,discouraged(blocked)+4);
      minCost=Infinity;
      while(saved.length>1&&saved.at(-1).tick>target)saved.pop();
      const snapshot=saved.pop();
      launches.clear();probed.clear();
      stats.rewinds++;
      // A different control cadence gives different times of last contact.
      // Change it only at t=0 after exhausting all two-tick alternatives.
      if(stats.rewinds>momentumRetry)stride=3;
      width=initialWidth*(stats.rewinds>=4?stats.rewinds-2:1+stats.rewinds);
      beam=snapshot.beam;best=snapshot.best;stagnation=0;
      // Feed a dead-end observation back into the reverse search. Charging
      // just the failed tile during flight is too late to take a different
      // launch. Rebind cached hints by stable node id, never change a pose.
      if(stats.rewinds>1&&failures.size&&graph.levels.size>1){
        if(stats.rewinds>=4)failures.clear();
        graph=guidance(field,goal,null,profile,failures);
        landings=graph.nodes.filter(p=>p.cost<Infinity&&p.y>=minHeight);
        origin=graph.nodes[origin.id];
        route=guideLine(origin);
        beam=beam.map(n=>({...n,p:graph.nodes[n.p.id]}));
        stats.visited+=graph.visited;best=Infinity;
      }
      furthest=beam[0];
      stats.depth=snapshot.tick;
      if(report)report({stage:'rewind',at:coord(beam[0].s),from:t,stats:{...stats},width,stride,momentum:stats.rewinds>=momentumRetry,
        route,front:beam.map(n=>coord(n.s))});
      return snapshot.tick;
    }
    function solved(winner){
      const keys=pathOf(winner);
      stats.depth=keys.length;
      let state=start;
      for(const key of keys){
        state=field.step(state,actions[key]);
        if(!state||state.ejected||state.webbed||state.bank||field.sample(state).kind==='dry')
          throw Error('按键回放中途失效');
      }
      if(!finish(state,goal,field.sample(state)))throw Error('规划与真实按键回放不一致');
      if(report)report({stage:'solved',at:coord(state),stats:{...stats}});
      return {ok:true,stats,keys,route};
    }
    for(let t=0;t<ticks;t+=stride){
      if(precise&&t%12===0)saved.push({tick:t,beam,best});
      if(precise&&graph.levels.size>1&&(fast||stats.rewinds>=4 ||
          stats.rewinds>0&&beam[0].s.y===start.y&&beam[0].p.y===start.y&&
          failures.size===0))probeLaunch(beam[0],t);
      const list=launches.get(t+stride)??[],lost=[];
      launches.delete(t+stride);
      stats.depth=min(t+stride,ticks);
      let winner=list.find(n=>n.finished);
      for(const parent of beam){
        const initial=field.measure(parent.s);
        if(!initial)continue;
        for(let mask=0;mask<actions.length;mask++){
          let s=parent.s,g;
          const len=min(stride,ticks-t);
          for(let i=0;i<len;i++){
            stats.checks++;
            s=i?field.step(s,actions[mask]):field.resolve(initial,actions[mask]);
            if(!s||s.webbed||s.bank||s.ejected||s.y<minHeight||s.y<field.minY-.5){s=null;break;}
            g=field.sample(s);
            if(g.kind==='dry'||g.kind==='unknown'){s=null;break;}
            if(finish(s,goal,g)){
              if(!winner||i+1<winner.count)winner={s,mask,count:i+1,parent};
              break;
            }
          }
          if(winner)continue;
          if(precise&&s&&g.kind==='air'&&(!parent.air||parent.p.y>s.y&&s.vy<0)){
            const size=list.length;
            for(const q of landingOptions(s)){
              const next=evaluate(parent,s,g,len,mask,q);
              if(next)list.push(next);
            }
            if(list.length>size)continue;
          }
          const child=s&&evaluate(parent,s,g,len,mask);
          if(child)list.push(child);
          else{
            stats.pruned++;
            if(report&&lost.length<8)lost.push(coord(s??parent.s));
          }
        }
      }
      if(winner)return solved(winner);
      if(!list.length){
        if(launches.size){
          const due=min(...launches.keys());
          beam=launches.get(due);launches.delete(due);
          const finished=beam.find(n=>n.finished);
          if(finished)return solved(finished);
          beam.sort((a,b)=>a.score-b.score);
          if(beam[0].cost<minCost){furthest=beam[0];minCost=furthest.cost;}
          t=due-stride;stagnation=0;continue;
        }
        const retry=rewind(t);
        if(retry==null)return failure('所有按键分支均已淘汰');
        t=retry-stride;continue;
      }
      list.sort((a,b)=>a.score-b.score);
      const layer=[],spare=[],seen=new Set(),groups=new Map();
      // Reserve a few slots per distinct landing and velocity. A slow boat at
      // the last sliver of support must not evict every committed flight.
      if(precise){
        const diversity=[],rest=[],cells=new Set(),sites=new Map();
        for(const n of list){
          const k=[n.p.id,!!n.air,round(n.s.vx*9),round(n.s.vz*9),round(wrap(n.s.yaw+n.s.omega*4)/60)].join('/');
          const count=sites.get(n.p.id)??0;
          if(!cells.has(k)&&diversity.length<width*.56&&count<width*.13){
            cells.add(k);sites.set(n.p.id,count+1);diversity.push(n);
          }
          else rest.push(n);
        }
        list.length=0;list.push(...diversity,...rest);
      }
      for(const n of list){
        const s=n.s;
        const heading=round(wrap(s.yaw+3*s.omega)/15);
        const code=[n.p.id,round((s.x-n.p.x)*5),round((s.z-n.p.z)*5),round(s.y*5),
          round(s.vx*28),round(s.vz*28),round(s.vy*25),round(s.omega),heading,
          s.bubbleTime,s.underwaterTicks].join('/');
        if(seen.has(code))continue;
        seen.add(code);
        const group=heading*1000000+(n.p.id>>2);
        const total=groups.get(group)??0;
        groups.set(group,total+1);
        if(total<max(2,width>>4))layer.push(n);
        else if(spare.length<width)spare.push(n);
        if(layer.length>=width)break;
      }
      beam=layer.concat(spare.slice(0,width-layer.length));
      if(precise)beam.sort((a,b)=>a.score-b.score);
      const first=beam[0];
      if(precise)for(const branch of beam)if(branch.cost<minCost){
        furthest=branch;minCost=branch.cost;
      }
      if(first.cost<best-.15){best=first.cost;stagnation=0;}else stagnation+=stride;
      if(report){
        const path=[];
        for(let n=first;n;n=n.parent)path.push(coord(n.s));
        report({stage:'expand',at:coord(first.s),path:path.reverse(),front:beam.map(n=>coord(n.s)),
          lost,stats:{...stats},score:first.score,mask:first.mask});
      }
      if(stagnation>(canClimb?142:precise&&graph.levels.size>1?40:84)){
        const retry=rewind(t+stride);
        if(retry==null)return failure('本轮未找到能继续前进的状态');
        t=retry-stride;
      }
    }
    return failure('预演达到刻数上限');
  }
  root.IcerDriver=Object.freeze({validate,guidance,focus,finish,solve,installDriver});
})(globalThis,globalThis.IcerParkour);
