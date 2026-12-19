// Self-contained so the same solver can run inside local-file Web Workers and the test harness.
(function installParkour(root) {
  'use strict';
  const H = 1.375/2, HEIGHT = .5625, G = .04, EPS = 1e-7;
  const f32 = Math.fround, airDrag = f32(.9), {floor,ceil,abs,min,max,hypot,sqrt} = Math;
  const frictionByType = {ice:f32(.98),packed:f32(.98),blue:f32(.989)};
  // Collision shapes are independent of the visual models, in sixteenths of a block.
  const shapes={candles:[5,6,11,9,6],bars:[7,7,9,9,16],cake:[1,1,15,15,8]};
  const materials = new Set(['ice','packed','blue','ground','block','magma','soul','water','flow','up','down','web',...Object.keys(shapes)]);
  const scale=10430.378350470453, radians=f32(Math.PI/180);
  const sin=Float32Array.from({length:65536},(_,n)=>Math.sin(n*(2*Math.PI/65536)));
  // The input hook receives already damped motion. Preserve the game's float multiply
  // before adding the impulse to the double-precision world velocity.
  function propel(s,k){
    let omega=f32(s.omega);
    if(k.a)omega=f32(omega-1);
    if(k.d)omega=f32(omega+1);
    const yaw=f32(f32(s.yaw)+omega),angle=f32(yaw*radians)*scale;
    let a=k.a!==k.d&&!k.w&&!k.s?f32(.005):0;
    if(k.w)a=f32(a+f32(.04));
    if(k.s)a=f32(a-f32(.005));
    return {vx:s.vx+f32(a*sin[Math.trunc(-angle)&65535]),
      vz:s.vz+f32(a*sin[Math.trunc(angle+16384)&65535]),yaw,omega};
  }
  const wet = type => ['water','flow','up','down'].includes(type);
  const key = (x,z) => x*262144+z;
  const actions = [1,0,-1].flatMap(t => [0,1,-1].map(u =>
    Object.freeze({w:t>0,s:t<0,a:u<0,d:u>0})));
  const idle = actions[3];
  const ice = type => type==='blue'||type==='ice'||type==='packed';
  const first = x=>floor(x)-(x<floor(x)+H?1:0);
  const last = x=>floor(x)+(x>floor(x)+1-H?1:0);
  const startState = s=>({x:s.x,y:s.y,z:s.z,yaw:f32(s.yaw),vx:0,vy:0,vz:0,omega:0,tick:0,
    medium:'ON_LAND',bubbleTime:0,underwaterTicks:0,ejected:false,lastYd:0,friction:1,webbed:false,bank:false});

  function intersects(a,b,c,margin){
    let near=0,far=1;
    for(const [p,d,lo,hi] of [[a.x,b.x-a.x,c.loX-margin,c.hiX+margin],
                               [a.z,b.z-a.z,c.loZ-margin,c.hiZ+margin]]){
      if(!d){if((margin?p<=lo:p<lo)||p>=hi)return false;}
      else {near=max(near,((d>0?lo:hi)-p)/d);far=min(far,((d>0?hi:lo)-p)/d);}
    }
    if(near<far)return true;
    if(margin)return false;
    const inside=p=>p.x>=c.loX&&p.x<c.hiX&&p.z>=c.loZ&&p.z<c.hiZ;
    return inside(a)||inside(b);
  }

  // Version 4 uses integer block BOTTOM y. No implicit ground outside the listed columns.
  class Volume {
    constructor(blocks,unknown=[]) {
      if (!Array.isArray(blocks)||blocks.length>250000||!Array.isArray(unknown)||unknown.length>250000)
        throw Error('多层地图过大或缺少方块');
      this.columns=new Map(); this.blocks=[]; this.unknown=new Set();
      this.minY=Infinity; this.maxY=-Infinity; this.hasWater=false;this.hasWebs=false;this.hasBanks=false;
      const valid=n=>Number.isInteger(n)&&abs(n)<=100000;
      for (const {x,z} of unknown) {
        if (!valid(x)||!valid(z)) throw Error('未知区坐标无效');
        this.unknown.add(key(x,z));
      }
      for (const b of blocks) this.add(b);
    }
    add(b) {
      const {x,y,z,type}=b;
      if (![x,y,z].every(v=>Number.isInteger(v)&&abs(v)<=100000)||!materials.has(type))
        throw Error('方块坐标或类型无效');
      const k=key(x,z), col=this.columns.get(k)??[];
      if (col.some(c=>c.y===y)) throw Error('同一位置存在重复方块');
      const fixed=shapes[type];
      if(fixed&&(b.height!=null||b.box||b.boxes))throw Error('原版障碍使用固定碰撞箱');
      const water=wet(type), h=fixed?fixed[4]/16:water?(b.height??8/9):(b.height??1);
      if (!Number.isFinite(h)||h<=0||h>(water?1:2)) throw Error('方块高度无效');
      const flow=b.flow??[0,0,0];
      if (!Array.isArray(flow)||flow.length!==3||!flow.every(n=>Number.isFinite(n)&&abs(n)<=1))
        throw Error('水流无效');
      const parts=fixed?[fixed.slice(0,4).map(n=>n/16)]:b.boxes??[b.box??[0,0,1,1]];
      if (!Array.isArray(parts)||!parts.length||parts.length>16||parts.length>1&&type!=='block')
        throw Error('碰撞箱数量无效');
      for(const box of parts) {
        if (!Array.isArray(box)||box.length!==4||!box.every(n=>Number.isFinite(n)&&n>=0&&n<=1)
            ||box[0]>=box[2]||box[1]>=box[3]) throw Error('碰撞箱无效');
      }
      const box=parts[0];
      const web=type==='web';
      if(web&&(b.height!=null||b.box||b.boxes))throw Error('蜘蛛网按整格判定');
      const c={x,y,z,type,water,ice:ice(type),web,flow,height:water?f32(h):h,
        loX:x+box[0],hiX:x+box[2],loZ:z+box[1],hiZ:z+box[3],top:y+h,
        friction:frictionByType[type]??f32(.6),bubble:type==='up'?1:type==='down'?-1:0};
      if(parts.length>1)c.shapes=parts.map(r=>({...c,loX:x+r[0],hiX:x+r[2],loZ:z+r[1],hiZ:z+r[3]}));
      col.push(c); col.sort((a,b)=>a.y-b.y);
      this.columns.set(k,col); this.blocks.push(c);
      this.minY=min(this.minY,y); this.maxY=max(this.maxY,y+h);
      if(water)this.hasWater=true;
      if(web)this.hasWebs=true;
      if(!c.ice&&!water&&!web)this.hasBanks=true;
    }
    cell(x,y,z) {return this.columns.get(key(x,z))?.find(c=>c.y===y);}
    open(c) {return !this.cell(c.x,c.y+1,c.z);}
    level(c) {return f32(c.y+(this.cell(c.x,c.y+1,c.z)?.water?1:c.height));}
    sample(s) {
      const {x,y,z}=s, top=y+HEIGHT+.001;
      let sum=0,n=0,onIce=false,level=-Infinity,under=false,flowing=false,bubble=0;
      for(let i=first(x);i<=last(x);i++)for(let j=first(z);j<=last(z);j++){
        const k=key(i,j); if(this.unknown.has(k))return {kind:'unknown',friction:0};
        const col=this.columns.get(k); if(!col)continue;
        for(const c of col){
          if(c.web)continue;
          if(c.water){
            if(c.y>top||c.y+1<=y)continue;
            const h=this.level(c);
            if(c.y<=floor(y+.001)&&h>y)level=max(level,h);
            if(h>top){under=true; if(c.type==='flow')flowing=true;}
            if(c.bubble&&c.y<y+HEIGHT)bubble=c.bubble;
          }else if(c.y<y&&c.top>y-.001&&(c.shapes?
            c.shapes.some(b=>x>b.loX-H&&x<b.hiX+H&&z>b.loZ-H&&z<b.hiZ+H):
            x>c.loX-H&&x<c.hiX+H&&z>c.loZ-H&&z<c.hiZ+H)){
            sum=f32(sum+c.friction);n++;
            if(c.ice&&abs(y-c.top)<=EPS)onIce=true;
          }
        }
      }
      if(under||level>y)return {kind:'water',level:under?y+HEIGHT:level,bubble,
        medium:flowing?'UNDER_FLOWING_WATER':under?'UNDER_WATER':'IN_WATER',
        friction:under&&!flowing?f32(.45):airDrag};
      return n?{kind:onIce?'ice':'dry',friction:f32(sum/n),medium:'ON_LAND'}:
        {kind:'air',friction:airDrag,medium:'IN_AIR'};
    }
    boxes(x,z,x2,z2,low,high){
      const boxes=[];
      for(let i=first(min(x,x2));i<=last(max(x,x2));i++)
        for(let j=first(min(z,z2));j<=last(max(z,z2));j++){
          const k=key(i,j);
          if(this.unknown.has(k))return null;
          const col=this.columns.get(k);
          if(col)for(const c of col)if(!c.web&&!c.water&&c.y<high-EPS&&c.top>low+EPS){
            if(c.shapes)boxes.push(...c.shapes);else boxes.push(c);
          }
        }
      return boxes;
    }
    snag(a,b,y,y2=y){
      if(!this.hasWebs)return false;
      for(let i=first(min(a.x,b.x));i<=last(max(a.x,b.x));i++)
        for(let j=first(min(a.z,b.z));j<=last(max(a.z,b.z));j++){
          const col=this.columns.get(key(i,j));
          if(col)for(const c of col)if(c.web&&c.y<max(y,y2)+HEIGHT-EPS&&c.top>min(y,y2)+EPS&&
            intersects(a,b,c,H))return true;
        }
      return false;
    }
    onBank(a,b,y){
      if(!this.hasBanks)return false;
      for(let i=floor(min(a.x,b.x));i<=floor(max(a.x,b.x));i++)
        for(let j=floor(min(a.z,b.z));j<=floor(max(a.z,b.z));j++){
          const col=this.columns.get(key(i,j));
          if(col)for(const c of col)if(!c.web&&!c.water&&!c.ice&&abs(c.top-y)<=EPS&&
            (c.shapes?c.shapes.some(r=>intersects(a,b,r,0)):intersects(a,b,c,0)))return true;
        }
      return false;
    }
    clear(a,b,y,route=true){
      if(route&&(this.snag(a,b,y)||this.onBank(a,b,y)))return false;
      const boxes=this.boxes(a.x,a.z,b.x,b.z,y,y+HEIGHT);
      if(!boxes)return false;
      for(const c of boxes)if(intersects(a,b,c,H))return false;
      return true;
    }
    measure(s,g=this.sample(s)){
      if(g.kind==='unknown')return null;
      let {x,y,z,vx,vy,vz,lastYd}=s;
      let {medium,friction}=g;
      const underwaterTicks=medium.startsWith('UNDER_')?s.underwaterTicks+1:0;
      const ejected=s.ejected||underwaterTicks>=60;
      if(this.hasWater){
        let dx=0,dy=0,dz=0,depth=0;
        for(let i=floor(x-H+.001);i<ceil(x+H-.001);i++)for(let j=floor(y+.001);j<ceil(y+HEIGHT-.001);j++)
          for(let k=floor(z-H+.001);k<ceil(z+H-.001);k++){
            const c=this.cell(i,j,k); if(!c?.water)continue;
            const d=c.y+(this.cell(i,j+1,k)?.water?1:c.height)-y;if(d<.001)continue;
            depth=max(depth,d);
            const scale=depth<.4?depth:1;
            dx+=scale*c.flow[0];dy+=scale*c.flow[1];dz+=scale*c.flow[2];
          }
        const d2=dx*dx+dy*dy+dz*dz;
        if(d2>=f32(1e-5)){const f=.014/sqrt(d2);vx+=dx*f;vy+=dy*f;vz+=dz*f;}
      }
      if(s.medium==='IN_AIR'&&g.kind==='water'){
        const end=ceil(y+HEIGHT-lastYd);
        let level=end+1;
        for(let j=floor(y+HEIGHT);j<end;j++){
          let h=0;
          for(let i=first(x);i<=last(x);i++)for(let k=first(z);k<=last(z);k++){
            const c=this.cell(i,j,k);if(c?.water)h=max(h,this.cell(i,j+1,k)?.water?1:c.height);
          }
          if(h<1){level=f32(j+h);break;}
        }
        const splash=f32(level-HEIGHT)+.101;
        if(this.clear(s,s,splash,false)){y=splash;vy=0;lastYd=0;}
        medium='IN_WATER';friction=1;
      }else{
        const lift=medium==='UNDER_WATER'?f32(.01):medium==='IN_WATER'?(g.level-y)/HEIGHT:0;
        vy-=medium==='UNDER_FLOWING_WATER'?.0007:G;
        if(lift>0)vy=(vy+lift*(G/.65))*.75;
      }
      return {...s,x,y,z,vx:vx*friction,vy,vz:vz*friction,omega:f32(f32(s.omega)*friction),lastYd,
        medium,friction,underwaterTicks,ejected};
    }
    resolve(s,keys){
      if(!s||s.ejected)return null;
      let {x,y,z,vy,bubbleTime,ejected}=s;
      let {vx,vz,yaw,omega}=propel(s,keys);
      if(s.webbed){vx*=.25;vz*=.25;vy*=f32(.05);}
      const lastYd=vy,xFirst=abs(vx)>=abs(vz);
      const boxes=this.boxes(x,z,x+vx,z+vz,min(y,y+vy),max(y,y+vy)+HEIGHT);
      if(!boxes)return null;
      let dy=vy;
      for(const b of boxes){
        if(x+H<=b.loX+EPS||x-H>=b.hiX-EPS||z+H<=b.loZ+EPS||z-H>=b.hiZ-EPS)continue;
        if(b.top<=y+EPS){if(vy<0)dy=max(dy,b.top-y);}
        else if(b.y>=y+HEIGHT-EPS){if(vy>0)dy=min(dy,b.y-y-HEIGHT);}
        else return null;
      }
      y+=dy;
      function clip(axis,p,q,d){
        if(!d)return 0;
        for(const b of boxes){
          if(b.top<=y+EPS||b.y>=y+HEIGHT-EPS)continue;
          if(q+H<= (axis?b.loZ:b.loX)+EPS||q-H>= (axis?b.hiZ:b.hiX)-EPS)continue;
          const gap=d>0?(axis?b.loX:b.loZ)-p-H:(axis?b.hiX:b.hiZ)-p+H;
          if(d>0&&gap>=-EPS)d=min(d,gap);
          else if(d<0&&gap<=EPS)d=max(d,gap);
        }
        return d;
      }
      let dx,dz;
      if(abs(vx)>=abs(vz)){dx=clip(true,x,z,vx);dz=clip(false,z,x+dx,vz);}
      else {dz=clip(false,z,x,vz);dx=clip(true,x,z+dz,vx);}
      const actual=dx*dx+dy*dy+dz*dz;
      if(actual>EPS||vx*vx+vy*vy+vz*vz-actual<EPS){x+=dx;z+=dz;}else y=s.y;
      if(abs(vx-dx)>=f32(1e-5))vx=0;
      if(abs(vz-dz)>=f32(1e-5))vz=0;
      if(dy!==vy)vy=0;
      if(s.webbed)vx=vy=vz=0;
      const corner=xFirst?{x,z:s.z}:{x:s.x,z};
      const webbed=this.hasWebs&&(this.snag(s,s,s.y,y)||this.snag(s,corner,y)||this.snag(corner,{x,z},y));
      const bank=this.hasBanks&&this.onBank(s,{x,z},y);
      let surface=0;
      if(this.hasWater)for(let pass=0;pass<2;pass++)for(let k=first(z);k<=last(z);k++)
        for(let j=floor(y);j<ceil(y+HEIGHT);j++)for(let i=first(x);i<=last(x);i++){
          const c=this.cell(i,j,k);
          if(!c?.bubble)continue;
          if(this.open(c))surface=c.bubble;
          else vy=c.bubble>0?min(.7,vy+.06):max(-.3,vy-.03);
        }
      bubbleTime=surface?(bubbleTime||60)-1:0;
      if(surface&&bubbleTime===0){if(surface<0){vy-=.7;ejected=true;}else vy=.6;}
      return {x,y,z,vx,vy,vz,yaw,omega,tick:s.tick+1,friction:s.friction,medium:s.medium,
        bubbleTime,underwaterTicks:s.underwaterTicks,ejected,lastYd,webbed,bank};
    }
    step(s,keys){return this.resolve(this.measure(s),keys);}
  }
  root.IcerParkour=Object.freeze({Volume,actions,idle,startState,ice,wet,propel,H,HEIGHT,installParkour});
})(globalThis);
