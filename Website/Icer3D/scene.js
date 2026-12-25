async function createIceScene(T, $, resource) {
  const canvas=$('scene'),{min,max,sin,cos,PI}=Math, clamp=(v,a,b)=>min(b,max(a,v));
  const renderer=new T.WebGLRenderer({canvas,antialias:true,alpha:true,powerPreference:'high-performance'});
  renderer.setPixelRatio(min(devicePixelRatio,2));
  const scene=new T.Scene(), cam=new T.PerspectiveCamera(42,1,.04,8000);
  const world=new T.Group(), overlay=new T.Group(), vessel=new T.Group(), body=new T.Group();
  const v=(x=0,y=0,z=0)=>new T.Vector3(x,y,z);
  const vec=p=>v(p.x,p.y,p.z);
  const hemi=new T.HemisphereLight(0xe6f4ff,0xa7c2df,1.96);
  const sun=new T.DirectionalLight(0xfff6e9,2.05);
  sun.position.set(-7,16,8);
  scene.add(world,overlay,vessel,hemi,sun);
  vessel.add(body);
  const textures={},anim=[];
  await Promise.all(Object.keys(resource.files).map(async k=>{
    const t=await new T.TextureLoader().loadAsync(resource.images?.[k]??('mc/'+k+'.png'));
    t.magFilter=T.NearestFilter;t.minFilter=T.NearestMipmapLinearFilter;t.colorSpace=T.SRGBColorSpace;
    t.anisotropy=min(8,renderer.capabilities.getMaxAnisotropy());
    if(resource.animation[k]){
      const n=t.image.height/t.image.width;
      t.repeat.y=1/n;
      anim.push({t,n,ms:(resource.animation[k].frametime??1)*50});
    }
    textures[k]=t;
  }));
  const boatMat=new T.MeshLambertMaterial({map:textures.boat,side:T.DoubleSide,alphaTest:.2});
  const oars=[];
  body.position.y=.375;body.scale.set(-1,-1,1);
  // Renderer's matrix is R(180-yaw) S(-1,-1,1) R(90). Y rotation and X
  // reflection do not commute so put the last rotation on a separate group.
  const inner=new T.Group();inner.rotation.y=PI/2;body.add(inner);
  for(const [name,part] of Object.entries(resource.boat)){
    const mesh=new T.BufferGeometry(),xyz=[],uv=[];
    for(const [x,y,z,u,w] of part.vertices){xyz.push(x,y,z);uv.push(u,1-w);}
    mesh.setAttribute('position',new T.Float32BufferAttribute(xyz,3));
    mesh.setAttribute('uv',new T.Float32BufferAttribute(uv,2));
    mesh.computeVertexNormals();
    const item=new T.Mesh(mesh,boatMat);
    item.position.fromArray(part.pivot);
    item.rotation.set(...part.angles,'ZYX');
    if(name.endsWith('_paddle'))oars[name.startsWith('left')?0:1]=item;
    inner.add(item);
  }
  function thumbnail(canvas,island){
    const ctx=canvas.getContext('2d');
    function tile(x,y,label){
      const face=(a,b,c,d,tx,ty,shade)=>{
        ctx.setTransform(a,b,c,d,tx,ty);
        ctx.drawImage(textures[label].image,0,0,16,16);
        ctx.fillStyle='rgba(8,32,78,'+shade+')';ctx.fillRect(0,0,16,16);
      };
      face(1,.48,-1,.48,x,y,0);
      face(1,.48,0,.95,x-16,y+7.68,.34);
      face(1,-.48,0,.95,x,y+15.36,.17);
    }
    ctx.imageSmoothingEnabled=false;
    if(island){
      for(const [x,y] of [[127,7],[68,33],[186,33],[127,59]])
        for(let i=0;i<2;i++)for(let j=0;j<2;j++)tile(x+(i-j)*16,y+(i+j)*7.68,i?'packed':'blue');
    }else{
      for(const [x,y,k] of [[66,12,'packed'],[128,35,'ice'],[182,61,'blue']])
        for(let i=0;i<3;i++)tile(x+i*16,y+i*7.68,k);
    }
    ctx.resetTransform();
  }
  for(const button of $('kinds').children)thumbnail(button.firstElementChild,button.dataset.kind==='islands');
  const materials={},cube=new T.BoxGeometry(1,1,1),balls=new T.SphereGeometry(1,8,6);
  // Read face UVs, rotations, pivots and element bounds from the installed
  // block models. Group faces by texture so a whole row uses one draw per atlas.
  const detailMeshes={};
  if(!resource.details)throw Error('请重新运行 Icer3D.cmd 更新本机模型缓存');
  for(const [key,parts] of Object.entries(resource.details)){
    const batches=new Map();
    for(const part of parts){
      const [a,b,c]=part.from,[d,e,f]=part.to;
      const sides={
        north:[[d,e,c],[a,e,c],[a,b,c],[d,b,c],[16-d,16-e,16-a,16-b]],
        south:[[a,e,f],[d,e,f],[d,b,f],[a,b,f],[a,16-e,d,16-b]],
        east:[[d,e,f],[d,e,c],[d,b,c],[d,b,f],[16-f,16-e,16-c,16-b]],
        west:[[a,e,c],[a,e,f],[a,b,f],[a,b,c],[c,16-e,f,16-b]],
        up:[[a,e,c],[d,e,c],[d,e,f],[a,e,f],[a,c,d,f]],
        down:[[a,b,f],[d,b,f],[d,b,c],[a,b,c],[a,16-f,d,16-c]]
      };
      for(const [dir,face] of Object.entries(part.faces)){
        const id=face.texture,points=sides[dir];
        if(!batches.has(id))batches.set(id,{xyz:[],uv:[]});
        const {xyz,uv}=batches.get(id),[l,t,r,h]=face.uv??points[4];
        const rot=part.rotation;
        for(const i of [0,2,1,0,3,2]){
          const pt=v(...points[i]);
          if(rot){
            const pivot=v(...rot.origin),axis=v();axis[rot.axis]=1;
            const angle=rot.angle*PI/180;
            pt.sub(pivot).applyAxisAngle(axis,angle);
            if(rot.rescale){
              const factor=1/cos(angle);
              for(const ax of ['x','y','z'])if(ax!==rot.axis)pt[ax]*=factor;
            }
            pt.add(pivot);
          }
          xyz.push(pt.x/16,pt.y/16,pt.z/16);
          const j=(i+(face.rotation??0)/90)%4;
          uv.push((j===0||j===3?l:r)/16,1-(j<2?t:h)/16);
        }
      }
    }
    detailMeshes[key]=Array.from(batches,([id,{xyz,uv}])=>{
      const geom=new T.BufferGeometry();
      geom.setAttribute('position',new T.Float32BufferAttribute(xyz,3));
      geom.setAttribute('uv',new T.Float32BufferAttribute(uv,2));
      geom.computeVertexNormals();
      const material=materials['detail/'+id]??=new T.MeshLambertMaterial({map:textures[id],alphaTest:.21});
      return {geom,material};
    });
  }
  for(const key of Object.keys(resource.cubes)){
    const m=resource.cubes[key][0];
    materials[key]=new T.MeshLambertMaterial({map:textures[m.faces.up.texture],side:T.FrontSide,
      transparent:key==='ice',opacity:key==='ice'?.92:1});
  }
  for(const k of ['water','flow','up','down']){
    materials[k]=new T.MeshLambertMaterial({map:textures[k==='flow'?'flow':'water'],
      color:k==='up'?0x59ddeb:k==='down'?0x607be0:0x418cfa,transparent:true,opacity:.75});
  }
  // In close views cut only foreground fragments on the lines of sight to the
  // hull and its near landing. Keep collision geometry and the full overview intact.
  const sight={value:new T.Vector4()},ahead={value:new T.Vector4()};
  for(const m of Object.values(materials))m.onBeforeCompile=shader=>{
    Object.assign(shader.uniforms,{sight,ahead});
    shader.fragmentShader='uniform vec4 sight, ahead;\n'+shader.fragmentShader.replace('#include <clipping_planes_fragment>',`
      #include <clipping_planes_fragment>
      if(sight.w>0.0){
        vec2 ab=ahead.xy-sight.xy;
        float t=clamp(dot(gl_FragCoord.xy-sight.xy,ab)/max(1.0,dot(ab,ab)),0.0,1.0);
        vec4 mark=mix(sight,ahead,t);
        float dist=distance(gl_FragCoord.xy,mark.xy)/mark.w;
        float nearer=mark.z-1.0/gl_FragCoord.w;
        float cut=(1.0-smoothstep(.68,1.0,dist))*smoothstep(.26,.75,nearer);
        if(cut>0.0&&fract(52.982*fract(dot(floor(gl_FragCoord.xy),vec2(.06711,.00583))))<cut)discard;
      }`);
  };
  const obj=new T.Object3D(),grid=new T.GridHelper(256,128,0x4c7692,0x486579);
  grid.material.transparent=true;grid.material.opacity=.14;grid.material.depthWrite=false;
  scene.add(grid);
  const bubbleGroups=[];
  const minv=v(),maxv=v();
  let data,ground=[],state,goal,mode='overview',mapHeading=0;
  const pose={angle:-.8,tilt:.7,distance:28,look:v()},target={...pose,look:v()};
  const wrapped=n=>Math.atan2(sin(n),cos(n));
  const align=angle=>target.angle+=wrapped(angle-target.angle);
  let force=true,first=true,drag=null;
  function dispose(group){
    for(const item of [...group.children]){
      group.remove(item);
      if(item.isInstancedMesh)item.dispose();
      if(item.userData.dynamic){item.geometry.dispose();item.material.dispose();}
    }
  }
  function instances(group,geometry,material,n,fn){
    if(!n)return;
    const mesh=new T.InstancedMesh(geometry,material,n);
    mesh.frustumCulled=false;
    obj.rotation.set(0,0,0);
    for(let i=0;i<n;i++){fn(obj,i);obj.updateMatrix();mesh.setMatrixAt(i,obj.matrix);}
    group.add(mesh);return mesh;
  }
  function blocks(rows){
    if(ground===rows)return;
    ground=rows;
    dispose(world);bubbleGroups.length=0;
    const byType=new Map();
    for(const b of rows){
      if(!byType.has(b.type))byType.set(b.type,[]);
      if(b.boxes)for(const box of b.boxes)byType.get(b.type).push({...b,box});
      else byType.get(b.type).push(b);
    }
    const water=new Set(rows.filter(b=>IcerParkour.wet(b.type)).map(b=>[b.x,b.y,b.z].join(',')));
    for(const [k,list] of byType){
      if(detailMeshes[k]){
        for(const {geom,material} of detailMeshes[k])instances(world,geom,material,list.length,(o,i)=>{
          const b=list[i];o.scale.set(1,1,1);o.position.set(b.x,b.y,b.z);
        });
        continue;
      }
      const model=resource.cubes[k]?.[0];
      const bounds=model?[model.from[0]/16,model.from[2]/16,model.to[0]/16,model.to[2]/16]:[0,0,1,1];
      instances(world,cube,materials[k],list.length,(o,i)=>{
        const b=list[i],box=b.box??bounds;
        const wet=IcerParkour.wet(k),stack=wet&&water.has([b.x,b.y+1,b.z].join(','));
        const h=stack?1:b.height??(wet?8/9:(model.to[1]-model.from[1])/16);
        o.scale.set(box[2]-box[0],h,box[3]-box[1]);
        o.position.set(b.x+(box[0]+box[2])/2,b.y+h/2,b.z+(box[1]+box[3])/2);
      });
      if(k==='up'||k==='down'){
        const geo=new T.BufferGeometry(),pos=new Float32Array(list.length*4*3);
        geo.setAttribute('position',new T.BufferAttribute(pos,3));
        const pts=new T.Points(geo,new T.PointsMaterial({map:k==='up'?textures.bubble:textures.down,
          size:.19,transparent:true,opacity:.9,depthWrite:false}));
        pts.userData.dynamic=true;pts.frustumCulled=false;world.add(pts);bubbleGroups.push({pts,list,pos,k});
      }
    }
  }
  function track(points,color,radius=.038,offset=.16,dashed=false){
    if(points.length<2)return;
    const lineMaterial=ink(color);
    instances(overlay,cube,lineMaterial,points.length-1,(o,i)=>{
      const a=vec(points[i]),b=vec(points[i+1]);
      const d=a.distanceTo(b);
      o.position.lerpVectors(a,b,.5);o.position.y+=offset;
      const h=radius*max(1,pose.distance/36);
      o.scale.set(h*2,h*2,d*(dashed?.72:1)+.01);
      b.y+=offset;o.lookAt(b);
    });
  }
  const inks=new Map();
  function ink(color){
    if(!inks.has(color))inks.set(color,new T.MeshBasicMaterial({color,transparent:true,opacity:.92,depthWrite:false}));
    return inks.get(color);
  }
  function dots(points,color,radius=.095){
    instances(overlay,balls,ink(color),points.length,(o,i)=>{
      const p=points[i];o.position.set(p.x,p.y+.18,p.z);o.scale.setScalar(radius*max(1,pose.distance/45));
    });
  }
  function box(p,color){
    const dx=p.w/2,dz=p.d/2;
    const corners=[[-1,-1],[1,-1],[1,1],[-1,1],[-1,-1]].map(([x,z])=>({x:p.x+x*dx,y:p.y,z:p.z+z*dz}));
    track(corners,color,.032,.06);
  }
  function mark(id,point,show){
    const label=$(id);
    if(!show||!point){label.hidden=true;return;}
    const p=vec(point);p.y+=.8;p.project(cam);
    const x=(1+p.x)*canvas.clientWidth*.5,y=(1-p.y)*canvas.clientHeight*.5-17;
    label.hidden=absScreen(p,x,y);
    label.style.left=x+'px';label.style.top=y+'px';
  }
  function absScreen(p,x,y){
    return p.z>1||p.z< -1||x<25||x>canvas.clientWidth-25||y<70||y>canvas.clientHeight-43;
  }
  function setMap(map){
    data=map;state=map.spawn;
    const g=map.goal;
    goal={x:(g.x0+g.x1)/2,z:(g.z0+g.z1)/2,y:g.y,w:g.x1-g.x0,d:g.z1-g.z0};
    mapHeading=Math.atan2(map.spawn.z-goal.z,goal.x-map.spawn.x);
    minv.set(Infinity,Infinity,Infinity);maxv.set(-Infinity,-Infinity,-Infinity);
    for(const p of map.blocks){minv.min(vec(p));maxv.max(vec(p).addScalar(1));}
    minv.min(vec(state));maxv.max(vec(state));
    grid.position.lerpVectors(minv,maxv,.5);grid.position.y=minv.y-1.1;
    choose('overview',true);
  }
  function fit(){
    target.look.lerpVectors(minv,maxv,.5);
    align(mapHeading+(mode==='top'?0:.52));
    target.tilt=mode==='top'?PI*.499:.66;
    const axis=v(cos(target.angle),0,-sin(target.angle));
    const up=v(-sin(target.angle)*sin(target.tilt),cos(target.tilt),-cos(target.angle)*sin(target.tilt));
    const toward=v().crossVectors(axis,up);
    const slope=Math.tan(cam.fov*PI/360);
    let size=7;
    for(const x of [minv.x,maxv.x])for(const y of [minv.y,maxv.y])for(const z of [minv.z,maxv.z]){
      const d=v(x,y,z).sub(target.look);
      size=max(size,d.dot(toward)+max(Math.abs(d.dot(axis))/(slope*cam.aspect*.88),Math.abs(d.dot(up))/(slope*.78)));
    }
    target.distance=size;
  }
  function choose(next,snap=false){
    if(!data)return;
    mode=next;
    for(const b of $('cam').querySelectorAll('[data-cam]'))b.setAttribute('aria-pressed',String(b.dataset.cam===mode));
    if(mode==='overview'||mode==='top')fit();
    if(mode==='follow'||mode==='side')align(mapHeading+(mode==='follow'?-PI/2:0));
    force=snap;
  }
  let showEnd=true,peek=null;
  function display({rows,at,keys,route=[],path=[],front=[],lost=[],trials=[],finish=true,dashed=false,look=null,phase=[0,0]}){
    blocks(rows);state=at??data.spawn;peek=look;showEnd=finish;
    dispose(overlay);
    if(showEnd)box(goal,0x70ffbd);
    track(route,0x58edb5,.036,.12,true);track(path,0xffdb72,.046,.22,dashed);
    dots(front,0x67deff);dots(lost,0xff806a);
    for(const t of trials)box(t,t.ok?0x65ffb1:0xff775c);
    poseBoat(phase);
  }
  function interpolate(a,b,t){
    if(!b||!a)return;
    t=clamp(t,0,1);
    const mix=k=>a.at[k]+(b.at[k]-a.at[k])*t;
    state={...a.at,x:mix('x'),y:mix('y'),z:mix('z'),yaw:mix('yaw')};
    poseBoat(a.phase.map((p,i)=>p+(b.phase[i]-p)*t));
  }
  function poseBoat(phase){
    vessel.position.set(state.x,state.y,state.z);
    vessel.rotation.y=PI-(state.yaw??data.spawn.yaw)*PI/180;
    for(let i=0;i<2;i++){
      const f=phase[i];
      oars[i].rotation.x=-PI/3+(1+sin(-f))*PI/8;
      const yaw=sin(1-f)*PI/4;
      oars[i].rotation.y=i?PI-yaw:yaw;
    }
  }
  function update(dt,ms){
    if(!data)return;
    if(mode==='side'||mode==='follow'){
      const speed=Math.hypot(state.vx??0,state.vz??0);
      const dx=peek?peek.x-state.x:0,dz=peek?peek.z-state.z:0;
      const travel=speed>.025?Math.atan2(-state.vz,state.vx):Math.hypot(dx,dz)>.3?Math.atan2(-dz,dx):
        target.angle+(mode==='follow'?PI/2:0);
      const relief=peek?max(-4,min(4,peek.y-state.y)):0;
      const side=mode==='side';
      const want=travel+(side?0:-PI/2);
      align(force?want:pose.angle+clamp(wrapped(want-pose.angle),-.5,.5));
      target.look.set(state.x+dx*.32,state.y+.2+relief*.36,state.z+dz*.32);
      const span=8+min(35,speed*19);
      target.distance=side?max(span*(1-.16*min(1,Math.abs(relief)/2)),4+Math.abs(relief)*2):7+min(13,speed*8);
      const curve=Math.abs(sin(travel)*dx+cos(travel)*dz);
      const along=Math.abs(cos(travel)*dx-sin(travel)*dz);
      target.tilt=side?PI/18+clamp(.19*(curve-.75*along-.55),0,.72):.48;
    }
    const mix=force||first?1:1-Math.exp(-dt*6);
    const face=force||first?1:1-Math.exp(-dt*4.8);
    pose.look.lerp(target.look,force||first?1:1-Math.exp(-dt*13));
    pose.angle+=wrapped(target.angle-pose.angle)*face;
    pose.tilt+=(target.tilt-pose.tilt)*mix;
    pose.distance+=(target.distance-pose.distance)*mix;
    force=first=false;
    const c=cos(pose.tilt);
    cam.position.set(sin(pose.angle)*c,sin(pose.tilt),cos(pose.angle)*c).multiplyScalar(pose.distance).add(pose.look);
    cam.lookAt(pose.look);cam.updateMatrixWorld();
    function sightline(p,uniform,radius){
      const q=vec(p);q.y+=.27;
      q.applyMatrix4(cam.matrixWorldInverse);
      const depth=-q.z;
      q.applyMatrix4(cam.projectionMatrix);
      uniform.value.set((1+q.x)*canvas.width/2,(1+q.y)*canvas.height/2,depth,
        depth>0?radius*canvas.height*cam.projectionMatrix.elements[5]/(2*depth):0);
    }
    if(mode==='side'||mode==='follow'){
      sightline(state,sight,2.05);
      sightline(peek??state,ahead,1.45);
    }else sight.value.w=0;
    for(const {t,n,ms:delay} of anim)t.offset.y=1-(1+Math.floor(ms/delay)%n)/n;
    for(const {pts,list,pos,k} of bubbleGroups){
      for(let i=0;i<pos.length/3;i++){
        const b=list[i>>2],f=(ms/1000+i*.31)%1;
        pos[i*3]=b.x+.5+.33*cos(i*5+f);
        pos[i*3+1]=b.y+(k==='up'?f:1-f);
        pos[i*3+2]=b.z+.5+.28*sin(i*5+f);
      }
      pts.geometry.attributes.position.needsUpdate=true;
    }
    mark('start',data.spawn,mode!=='follow'&&mode!=='side'&&showEnd);
    mark('goal',goal,showEnd);
    renderer.render(scene,cam);
  }
  function resize(){
    const w=canvas.clientWidth,h=canvas.clientHeight;
    if(!w||!h)return;
    renderer.setSize(w,h,false);cam.aspect=w/h;cam.updateProjectionMatrix();
    if(data&&(mode==='overview'||mode==='top'))fit();
  }
  new ResizeObserver(resize).observe(canvas);resize();
  for(const evt of ['contextmenu','auxclick','dragstart','selectstart'])canvas.addEventListener(evt,e=>e.preventDefault());
  canvas.addEventListener('pointerdown',e=>{
    e.preventDefault();canvas.focus({preventScroll:true});canvas.setPointerCapture(e.pointerId);
    drag={id:e.pointerId,x:e.clientX,y:e.clientY,rotate:e.button===2||e.shiftKey};choose('free');
  });
  canvas.addEventListener('pointermove',e=>{
    if(!drag||drag.id!==e.pointerId)return;
    const dx=e.clientX-drag.x,dy=e.clientY-drag.y;
    drag.x=e.clientX;drag.y=e.clientY;
    if(drag.rotate){
      target.angle-=dx*.007;target.tilt=clamp(target.tilt+dy*.006,-1.53,1.568);
    }else{
      const scale=target.distance*.76/canvas.clientHeight;
      target.look.addScaledVector(v().setFromMatrixColumn(cam.matrixWorld,0),-dx*scale);
      target.look.addScaledVector(v().setFromMatrixColumn(cam.matrixWorld,1),dy*scale);
    }
  });
  for(const name of ['pointerup','pointercancel','lostpointercapture'])canvas.addEventListener(name,()=>{drag=null;});
  canvas.addEventListener('wheel',e=>{
    e.preventDefault();choose('free');target.distance=clamp(target.distance*Math.exp(e.deltaY*.0011),1.3,3500);
  },{passive:false});
  for(const b of $('cam').querySelectorAll('[data-cam]'))b.onclick=()=>choose(b.dataset.cam);
  $('fit').onclick=()=>choose('overview');
  return {setMap,choose,display,interpolate,update,resize,mode:()=>mode,pose:()=>({...pose,look:pose.look.toArray()})};
}
