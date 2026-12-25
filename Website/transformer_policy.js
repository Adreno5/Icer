(() => {
  'use strict';
  const CONTEXT_TICKS = 100, OBSERVATIONS = 61, MODEL_WIDTH = 48, HEADS = 4, BLOCKS = 2, FF_WIDTH = 96;
  const CRITIC_HIDDEN = Object.freeze([32, 32]);
  const OBSERVATION_SCHEMA = 'causal-100tick-state-controls-right-positive-v9';
  const REWARD_SCHEMA = 'route-distance-speed-controls-spin-v3';
  const DEFAULT_LEARNING_RATE = .00025, DEFAULT_BATCH_SIZE = 1024, DEFAULT_UPDATE_BATCH_SIZE = 128;
  const REWARD_SCALE = .05, EXPLORATION = .02, ADAM_EPSILON = 1e-5;
  const ACTIONS = Object.freeze([
    {label:'W',keys:{w:true}},{label:'A',keys:{a:true}},{label:'D',keys:{d:true}},
    {label:'S',keys:{s:true}},{label:'WA',keys:{w:true,a:true}},{label:'WD',keys:{w:true,d:true}},
    {label:'SA',keys:{s:true,a:true}},{label:'SD',keys:{s:true,d:true}},
  ]);
  let policyCounter = 0;

  class IceBoatPolicy {
    constructor() {
      if (!globalThis.tf) throw Error('TensorFlow.js 未加载');
      this.scope = `boat_transformer_${policyCounter++}`;
      this.parameters = new Map(); this.mirror = new Map(); this.seed = 26;
      this.add('embedding/kernel',[OBSERVATIONS,MODEL_WIDTH]); this.add('embedding/bias',[MODEL_WIDTH],'zeros');
      for(let block=0;block<BLOCKS;block++) {
        const p=`block_${block+1}`;
        for(const norm of ['attention_norm','ffn_norm']) {
          this.add(`${p}/${norm}/gamma`,[MODEL_WIDTH],'ones'); this.add(`${p}/${norm}/beta`,[MODEL_WIDTH],'zeros');
        }
        for(const [name,source,target] of [['qkv',MODEL_WIDTH,MODEL_WIDTH*3],['attention',MODEL_WIDTH,MODEL_WIDTH],
          ['ffn_up',MODEL_WIDTH,FF_WIDTH],['ffn_down',FF_WIDTH,MODEL_WIDTH]]) {
          this.add(`${p}/${name}/kernel`,[source,target]);this.add(`${p}/${name}/bias`,[target],'zeros');
        }
      }
      this.add('actor_norm/gamma',[MODEL_WIDTH],'ones');this.add('actor_norm/beta',[MODEL_WIDTH],'zeros');
      this.add('actions/kernel',[MODEL_WIDTH,ACTIONS.length],'small');this.add('actions/bias',[ACTIONS.length],'zeros');
      let source=OBSERVATIONS;
      CRITIC_HIDDEN.forEach((width,i)=>{this.add(`critic_${i+1}/kernel`,[source,width]);this.add(`critic_${i+1}/bias`,[width],'zeros');source=width;});
      this.add('value/kernel',[source,1],'small');this.add('value/bias',[1],'zeros');
      tf.tidy(()=>this.parameters.get('actions/bias').assign(tf.tensor1d([.3,0,0,0,.15,.15,0,0])));
      const critic=name=>name.startsWith('critic_')||name.startsWith('value/');
      this.actorVariables=[...this.parameters].filter(([name])=>!critic(name)).map(([,v])=>v);
      this.criticVariables=[...this.parameters].filter(([name])=>critic(name)).map(([,v])=>v);
      const half=MODEL_WIDTH/HEADS/2,cos=[],sin=[],causal=[];
      for(let t=0;t<CONTEXT_TICKS;t++) {
        for(let pair=0;pair<half;pair++){const angle=t/10000**(pair/half);cos.push(Math.cos(angle));sin.push(Math.sin(angle));}
        for(let key=0;key<CONTEXT_TICKS;key++)causal.push(Number(key<=t));
      }
      this.ropeCos=tf.tensor4d(cos,[1,1,CONTEXT_TICKS,half]);this.ropeSin=tf.tensor4d(sin,[1,1,CONTEXT_TICKS,half]);
      this.causal=tf.tensor4d(causal,[1,1,CONTEXT_TICKS,CONTEXT_TICKS],'bool');
      this.learningRate=DEFAULT_LEARNING_RATE;this.optimizer=tf.train.adam(this.learningRate,.9,.999,ADAM_EPSILON);
      this.updates=0;this.steps=0;this.diagnostics=null;this.rolloutBackend='cpu';this.rolloutBenchmarks=null;
      this.rewardSchema=REWARD_SCHEMA;
      this.syncWeights();
    }

    add(name,shape,initialization='glorot') {
      const seed=this.seed++;
      const variable=tf.tidy(()=>{
        const scale=Math.sqrt(6/(shape[0]+(shape[1]??shape[0])));
        const initial=initialization==='zeros'?tf.zeros(shape):initialization==='ones'?tf.ones(shape)
          :initialization==='small'?tf.randomNormal(shape,0,.01,'float32',seed):tf.randomUniform(shape,-scale,scale,'float32',seed);
        return tf.variable(initial,true,`${this.scope}/${name}`);
      });this.parameters.set(name,variable);
    }

    setLearningRate(value) {
      const next=Number(value);
      if(!Number.isFinite(next)||next<=0||next===this.learningRate)return this.learningRate;
      this.optimizer.dispose();this.learningRate=next;this.optimizer=tf.train.adam(next,.9,.999,ADAM_EPSILON);return next;
    }

    denseTensor(input,prefix) {
      const shape=input.shape,kernel=this.parameters.get(`${prefix}/kernel`);
      return tf.add(tf.matMul(input.reshape([-1,shape.at(-1)]),kernel),this.parameters.get(`${prefix}/bias`))
        .reshape([...shape.slice(0,-1),kernel.shape[1]]);
    }
    normTensor(input,prefix=null) {
      const {mean,variance}=tf.moments(input,input.rank-1,true);
      let output=tf.div(tf.sub(input,mean),tf.sqrt(tf.add(variance,1e-5)));
      if(prefix)output=tf.add(tf.mul(output,this.parameters.get(`${prefix}/gamma`)),this.parameters.get(`${prefix}/beta`));
      return output;
    }
    rotateTensor(input) {
      const [a,b]=tf.split(input,2,3);
      return tf.concat([tf.sub(tf.mul(a,this.ropeCos),tf.mul(b,this.ropeSin)),tf.add(tf.mul(a,this.ropeSin),tf.mul(b,this.ropeCos))],3);
    }

    forward(tokens,mask,inspect=false) {
      return tf.tidy(()=>{
        const batch=tokens.shape[0],depth=MODEL_WIDTH/HEADS;
        let hidden=tf.tanh(this.denseTensor(tokens,'embedding'));
        const allowed=tf.logicalAnd(this.causal,mask.reshape([batch,1,1,CONTEXT_TICKS]));
        const rowMask=mask.reshape([batch,CONTEXT_TICKS,1]).cast('float32'),attentions=[],activations=[];
        for(let block=0;block<BLOCKS;block++) {
          const p=`block_${block+1}`,normalized=this.normTensor(hidden,`${p}/attention_norm`);
          const split=tf.split(this.denseTensor(normalized,`${p}/qkv`),3,2);
          const reshape=t=>t.reshape([batch,CONTEXT_TICKS,HEADS,depth]).transpose([0,2,1,3]);
          const query=this.rotateTensor(reshape(split[0])),key=this.rotateTensor(reshape(split[1])),value=reshape(split[2]);
          const scores=tf.div(tf.matMul(query.reshape([batch*HEADS,CONTEXT_TICKS,depth]),
            key.reshape([batch*HEADS,CONTEXT_TICKS,depth]),false,true),Math.sqrt(depth)).reshape([batch,HEADS,CONTEXT_TICKS,CONTEXT_TICKS]);
          const weights=tf.softmax(tf.where(allowed,scores,tf.fill(scores.shape,-1e9)),-1);
          const attended=tf.matMul(weights.reshape([batch*HEADS,CONTEXT_TICKS,CONTEXT_TICKS]),value.reshape([batch*HEADS,CONTEXT_TICKS,depth]))
            .reshape([batch,HEADS,CONTEXT_TICKS,depth]).transpose([0,2,1,3]).reshape([batch,CONTEXT_TICKS,MODEL_WIDTH]);
          hidden=tf.mul(tf.add(hidden,this.denseTensor(attended,`${p}/attention`)),rowMask);
          const up=this.denseTensor(this.normTensor(hidden,`${p}/ffn_norm`),`${p}/ffn_up`);
          hidden=tf.mul(tf.add(hidden,this.denseTensor(tf.mul(up,tf.sigmoid(tf.mul(1.702,up))),`${p}/ffn_down`)),rowMask);
          if(inspect){attentions.push(tf.mul(weights,mask.reshape([batch,1,CONTEXT_TICKS,1]).cast('float32')));
            activations.push(hidden.slice([0,CONTEXT_TICKS-1,0],[-1,1,-1]).squeeze([1]));}
        }
        const embedding=this.normTensor(hidden.slice([0,CONTEXT_TICKS-1,0],[-1,1,-1]).squeeze([1]),'actor_norm');
        const logits=this.denseTensor(embedding,'actions');
        let current=tokens.slice([0,CONTEXT_TICKS-1,0],[-1,1,-1]).squeeze([1]);const criticLayers=[];
        CRITIC_HIDDEN.forEach((_,i)=>{current=tf.tanh(this.normTensor(this.denseTensor(current,`critic_${i+1}`)));if(inspect)criticLayers.push(current);});
        const value=this.denseTensor(current,'value').squeeze([1]);
        return inspect?{logits,value,attentions,activations,embedding,criticLayers}:{logits,value};
      });
    }

    context(value) {
      const tokens=typeof value?.[0]==='number'?[value]:value;
      if(!Array.isArray(tokens)||!tokens.length||tokens.length>CONTEXT_TICKS
        ||tokens.some(token=>token.length!==OBSERVATIONS||token.some(x=>!Number.isFinite(x))))throw Error('Transformer 状态窗口无效');
      return tokens;
    }
    pack(contexts) {
      const data=new Float32Array(contexts.length*CONTEXT_TICKS*OBSERVATIONS),mask=new Uint8Array(contexts.length*CONTEXT_TICKS);
      contexts.forEach((source,batch)=>{
        const tokens=this.context(source),start=CONTEXT_TICKS-tokens.length;
        tokens.forEach((token,i)=>{data.set(token,(batch*CONTEXT_TICKS+start+i)*OBSERVATIONS);mask[batch*CONTEXT_TICKS+start+i]=1;});
      });
      return {tokens:tf.tensor3d(data,[contexts.length,CONTEXT_TICKS,OBSERVATIONS]),mask:tf.tensor2d(mask,[contexts.length,CONTEXT_TICKS],'bool')};
    }
    result(context,raw,value,sample,random,details={}) {
      const peak=Math.max(...raw),exps=raw.map(x=>Math.exp(x-peak)),sum=exps.reduce((a,b)=>a+b,0);
      const probabilities=exps.map(x=>(1-EXPLORATION)*x/sum+EXPLORATION/ACTIONS.length);let action=probabilities.indexOf(Math.max(...probabilities));
      if(sample){let threshold=random();for(let i=0;i<probabilities.length;i++){threshold-=probabilities[i];if(threshold<=0){action=i;break;}}}
      return {action,label:ACTIONS[action].label,keys:{w:false,a:false,s:false,d:false,...ACTIONS[action].keys},
        probability:probabilities[action],logProbability:Math.log(Math.max(1e-9,probabilities[action])),probabilities,value,
        contextLength:context.length,token:Array.from(context.at(-1)),...details};
    }

    linearCPU(input,prefix) {
      const kernel=this.mirror.get(`${prefix}/kernel`).values,bias=this.mirror.get(`${prefix}/bias`).values;
      const output=new Float32Array(bias),width=output.length;
      for(let i=0;i<input.length;i++){const x=input[i],offset=i*width;for(let j=0;j<width;j++)output[j]+=x*kernel[offset+j];}
      return output;
    }
    normCPU(input,prefix=null) {
      let mean=0;for(const x of input)mean+=x;mean/=input.length;
      let variance=0;for(const x of input)variance+=(x-mean)**2;variance/=input.length;
      const scale=1/Math.sqrt(variance+1e-5),output=new Float32Array(input.length);
      const gamma=prefix?this.mirror.get(`${prefix}/gamma`).values:null,beta=prefix?this.mirror.get(`${prefix}/beta`).values:null;
      for(let i=0;i<input.length;i++)output[i]=(input[i]-mean)*scale*(gamma?.[i]??1)+(beta?.[i]??0);
      return output;
    }

    fastDecide(source,sample=false,random=Math.random,inspect=true) {
      const context=this.context(source),count=context.length,depth=MODEL_WIDTH/HEADS,half=depth/2;
      let hidden=context.map(token=>this.linearCPU(token,'embedding').map(Math.tanh));const attentions=[],activations=[];
      for(let block=0;block<BLOCKS;block++) {
        const p=`block_${block+1}`,qkv=hidden.map(row=>this.linearCPU(this.normCPU(row,`${p}/attention_norm`),`${p}/qkv`));
        // Recompute the actual window. Cached deeper-layer KV would otherwise
        // retain information outside the window used by PPO.
        for(let t=0;t<count;t++)for(let head=0;head<HEADS;head++)for(let pair=0;pair<half;pair++) {
          const angle=t/10000**(pair/half),cos=Math.cos(angle),sin=Math.sin(angle);
          for(const base of [0,MODEL_WIDTH]){const a=base+head*depth+pair,b=a+half,x=qkv[t][a],y=qkv[t][b];qkv[t][a]=x*cos-y*sin;qkv[t][b]=x*sin+y*cos;}
        }
        const matrix=inspect?Array.from({length:HEADS},()=>new Float32Array(count*count)):null,next=[];
        for(let t=0;t<count;t++) {
          if(block===BLOCKS-1&&!inspect&&t!==count-1){next.push(hidden[t]);continue;}
          const attended=new Float32Array(MODEL_WIDTH);
          for(let head=0;head<HEADS;head++) {
            const scores=new Float64Array(t+1),offset=head*depth;let peak=-Infinity;
            for(let key=0;key<=t;key++){let dot=0;for(let d=0;d<depth;d++)dot+=qkv[t][offset+d]*qkv[key][MODEL_WIDTH+offset+d];
              scores[key]=dot/Math.sqrt(depth);peak=Math.max(peak,scores[key]);}
            let total=0;for(let key=0;key<=t;key++){scores[key]=Math.exp(scores[key]-peak);total+=scores[key];}
            for(let key=0;key<=t;key++){const probability=scores[key]/total;if(matrix)matrix[head][t*count+key]=probability;
              for(let d=0;d<depth;d++)attended[offset+d]+=probability*qkv[key][MODEL_WIDTH*2+offset+d];}
          }
          const addition=this.linearCPU(attended,`${p}/attention`),residual=hidden[t].map((x,i)=>x+addition[i]);
          const up=this.linearCPU(this.normCPU(residual,`${p}/ffn_norm`),`${p}/ffn_up`);
          for(let i=0;i<up.length;i++)up[i]*=1/(1+Math.exp(-1.702*up[i]));
          const down=this.linearCPU(up,`${p}/ffn_down`);next.push(residual.map((x,i)=>x+down[i]));
        }
        hidden=next;if(inspect){attentions.push(matrix.map(row=>Array.from(row)));activations.push(Array.from(hidden.at(-1)));}
      }
      const embedding=this.normCPU(hidden.at(-1),'actor_norm'),raw=Array.from(this.linearCPU(embedding,'actions'));
      let current=context.at(-1);const criticLayers=[];
      CRITIC_HIDDEN.forEach((_,i)=>{current=this.normCPU(this.linearCPU(current,`critic_${i+1}`)).map(Math.tanh);if(inspect)criticLayers.push(Array.from(current));});
      return this.result(context,raw,this.linearCPU(current,'value')[0],sample,random,
        {attentions,activations,embedding:inspect?Array.from(embedding):[],criticLayers});
    }
    decide(context,sample=false,random=Math.random){return this.fastDecide(context,sample,random,true);}
    async decideBatch(contexts,random=Math.random) {
      if(this.rolloutBackend!=='gpu'||tf.getBackend()==='cpu')return contexts.map(row=>this.fastDecide(row,true,random,false));
      const packed=this.pack(contexts),prediction=tf.tidy(()=>{const r=this.forward(packed.tokens,packed.mask);return tf.concat([r.logits,r.value.expandDims(1)],1);});
      try{const values=await prediction.data(),stride=ACTIONS.length+1;
        return contexts.map((row,i)=>this.result(row,Array.from(values.subarray(i*stride,i*stride+ACTIONS.length)),values[i*stride+ACTIONS.length],true,random));
      }finally{prediction.dispose();packed.tokens.dispose();packed.mask.dispose();}
    }
    async configureRollout(contexts){this.rolloutBackend=tf.getBackend()==='cpu'?'cpu':'gpu';await this.decideBatch(contexts,()=>.5);}

    estimateAdvantages(transitions,bootstrap=0) {
      const gamma=.995,lambda=.97,advantages=new Array(transitions.length),returns=new Array(transitions.length);let gae=0;
      for(let i=transitions.length-1;i>=0;i--){const s=transitions[i],next=s.done?0:(s.nextValue??transitions[i+1]?.value??bootstrap);
        gae=s.reward*REWARD_SCALE+gamma*next*(s.done?0:1)-s.value+gamma*lambda*(s.done||s.trajectoryEnd?0:1)*gae;advantages[i]=gae;returns[i]=gae+s.value;}
      const mean=advantages.reduce((a,b)=>a+b,0)/advantages.length,spread=Math.sqrt(advantages.reduce((a,b)=>a+(b-mean)**2,0)/advantages.length+1e-8);
      return {advantages:advantages.map(x=>(x-mean)/spread),returns};
    }

    gradientBatchSize(requested) {
      // Split by the device's actual storage-buffer limit, without changing
      // the user setting or the effective gradient batch.
      const limits=tf.getBackend()==='webgpu'?tf.backend().device?.limits:null;
      const binding=limits?.maxStorageBufferBindingSize;
      const tensorBytes=4*HEADS*CONTEXT_TICKS*CONTEXT_TICKS;
      return Number.isFinite(binding)?Math.min(requested,Math.max(1,Math.floor(binding/tensorBytes))):requested;
    }

    async update(transitions,bootstrap=0,random=Math.random,options={}) {
      if(!transitions.length)return NaN;this.setLearningRate(options.learningRate??this.learningRate);
      const requested=Number(options.updateBatchSize),configured=Number.isFinite(requested)&&requested>0?Math.max(1,Math.floor(requested)):DEFAULT_UPDATE_BATCH_SIZE;
      const micro=Math.min(this.gradientBatchSize(configured),transitions.length);
      const {advantages,returns}=this.estimateAdvantages(transitions,bootstrap),order=transitions.map((_,i)=>i);
      const groups=[this.actorVariables,this.criticVariables],variables=[...this.actorVariables,...this.criticVariables];
      const probeIds=Array.from({length:Math.min(micro,transitions.length)},(_,i)=>Math.floor(i*transitions.length/Math.min(micro,transitions.length)));
      const probe=this.pack(probeIds.map(i=>transitions[i].context)),probeReturns=tf.tensor1d(probeIds.map(i=>returns[i]));
      const probeReference=tf.tidy(()=>tf.add(tf.mul(tf.softmax(this.forward(probe.tokens,probe.mask).logits),1-EXPLORATION),EXPLORATION/ACTIONS.length));
      const probeReferenceLogs=tf.log(probeReference);
      const measure=()=>tf.tidy(()=>{
        const r=this.forward(probe.tokens,probe.mask),probabilities=tf.add(tf.mul(tf.softmax(r.logits),1-EXPLORATION),EXPLORATION/ACTIONS.length),logs=tf.log(probabilities);
        return tf.stack([tf.mean(tf.sum(tf.mul(probeReference,tf.sub(probeReferenceLogs,logs)),1)),tf.neg(tf.mean(tf.sum(tf.mul(probabilities,logs),1))),tf.mean(tf.square(tf.sub(r.value,probeReturns)))]);
      });
      let lastLoss=NaN,metrics=[0,0,0],epochsRun=0,optimizerSteps=0,rolledBack=false,stepScale=1,backtracks=0,gradientSamples=0,gradientBatches=0;
      try {
        for(let epoch=0;epoch<4;epoch++) {
          if(options.shouldStop?.())break;
          const snapshot=[...this.parameters.values()].map(v=>v.clone()),actorSnapshot=this.actorVariables.map(v=>v.clone());
          const accumulated=new Map(variables.map(v=>[v.name,tf.zeros(v.shape)]));
          let processed=0,epochLoss=0;
          try {
            for(let i=order.length-1;i>0;i--){const j=Math.floor(random()*(i+1));[order[i],order[j]]=[order[j],order[i]];}
            // All gradients in this pass use identical weights. Normalizing by
            // the full rollout count makes the last partial chunk contribute
            // its true weight, and makes splitting independent of Adam.
            for(let offset=0;offset<order.length;offset+=micro) {
              if(options.shouldStop?.())break;
              const ids=order.slice(offset,offset+micro),packed=this.pack(ids.map(i=>transitions[i].context));
              const acts=tf.tensor1d(ids.map(i=>transitions[i].action),'int32'),oldLog=tf.tensor1d(ids.map(i=>transitions[i].logProbability));
              const adv=tf.tensor1d(ids.map(i=>advantages[i])),target=tf.tensor1d(ids.map(i=>returns[i])),oldValue=tf.tensor1d(ids.map(i=>transitions[i].value));
              let result;
              try {
                result=tf.tidy(()=>tf.variableGrads(()=>{
                  const prediction=this.forward(packed.tokens,packed.mask);
                  const probabilities=tf.add(tf.mul(tf.softmax(prediction.logits),1-EXPLORATION),EXPLORATION/ACTIONS.length),logAll=tf.log(probabilities);
                  const selected=tf.sum(tf.mul(logAll,tf.oneHot(acts,ACTIONS.length)),1),ratio=tf.exp(tf.sub(selected,oldLog));
                  const policy=tf.neg(tf.mean(tf.minimum(tf.mul(ratio,adv),tf.mul(tf.clipByValue(ratio,.8,1.2),adv))));
                  const clippedValue=tf.add(oldValue,tf.clipByValue(tf.sub(prediction.value,oldValue),-.2,.2));
                  const critic=tf.mul(.5,tf.mean(tf.maximum(tf.square(tf.sub(prediction.value,target)),tf.square(tf.sub(clippedValue,target)))));
                  const entropy=tf.neg(tf.mean(tf.sum(tf.mul(probabilities,logAll),1))),centered=tf.sub(prediction.logits,tf.mean(prediction.logits,1,true));
                  return tf.add(tf.sub(tf.add(policy,critic),tf.mul(.01,entropy)),tf.mul(.0001,tf.mean(tf.square(centered))));
                },variables));
                const weight=ids.length/transitions.length;
                epochLoss+=(await result.value.data())[0]*weight;
                for(const v of variables) {
                  const previous=accumulated.get(v.name);
                  const next=tf.tidy(()=>tf.add(previous,tf.mul(result.grads[v.name],weight)));
                  accumulated.set(v.name,next);previous.dispose();
                }
                processed+=ids.length;gradientSamples+=ids.length;gradientBatches++;
              }finally{if(result)tf.dispose(result);packed.tokens.dispose();packed.mask.dispose();[acts,oldLog,adv,target,oldValue].forEach(t=>t.dispose());}
              options.onProgress?.({epoch:epoch+1,samples:processed,total:transitions.length,gradientBatches});
              await new Promise(resolve=>setTimeout(resolve,0));
            }
            // A pause discards the unfinished accumulation; it never applies
            // a biased prefix of the rollout or changes Adam's moments.
            if(processed!==transitions.length)break;
            lastLoss=epochLoss;
            tf.tidy(()=>{
              const clipped={};
              for(const group of groups) {
                const norm=tf.norm(tf.concat(group.map(v=>accumulated.get(v.name).reshape([-1]))));
                const scale=tf.minimum(1,tf.div(.5,tf.add(norm,1e-8)));
                for(const v of group)clipped[v.name]=tf.mul(accumulated.get(v.name),scale);
              }
              this.optimizer.applyGradients(clipped);
            });
            optimizerSteps++;
            const diagnostics=measure();try{metrics=Array.from(await diagnostics.data());}finally{diagnostics.dispose();}
            if(metrics.every(Number.isFinite)&&metrics[0]>.015) {
              const candidate=this.actorVariables.map(v=>v.clone());let scale=1;
              try {
                for(let attempt=0;attempt<16&&metrics[0]>.015;attempt++) {
                  scale*=.5;backtracks++;
                  tf.tidy(()=>this.actorVariables.forEach((v,i)=>v.assign(tf.add(actorSnapshot[i],tf.mul(tf.sub(candidate[i],actorSnapshot[i]),scale)))));
                  const check=measure();try{metrics=Array.from(await check.data());}finally{check.dispose();}
                }
                stepScale=Math.min(stepScale,scale);
              }finally{candidate.forEach(t=>t.dispose());}
            }
            if(!metrics.every(Number.isFinite)||!Number.isFinite(lastLoss)||metrics[0]>.015) {
              [...this.parameters.values()].forEach((v,i)=>v.assign(snapshot[i]));
              this.optimizer.dispose();this.optimizer=tf.train.adam(this.learningRate,.9,.999,ADAM_EPSILON);rolledBack=true;break;
            }
            epochsRun++;if(backtracks||metrics[0]>.012||options.shouldStop?.())break;
          }finally{snapshot.forEach(t=>t.dispose());actorSnapshot.forEach(t=>t.dispose());for(const t of accumulated.values())t.dispose();}
        }
      }finally{probe.tokens.dispose();probe.mask.dispose();[probeReference,probeReferenceLogs,probeReturns].forEach(t=>t.dispose());}
      await this.syncWeightsAsync();if(epochsRun)this.updates++;this.steps+=transitions.length;
      this.diagnostics={kl:metrics[0],entropy:metrics[1],valueError:metrics[2],epochs:epochsRun,optimizerSteps,updateBatchSize:configured,
        actualBatchSize:micro,trainedSamples:epochsRun?transitions.length:0,collectedSamples:transitions.length,gradientSamples,gradientBatches,
        rolledBack,stepScale,backtracks,rewardScale:REWARD_SCALE};
      return lastLoss;
    }

    syncWeights(){this.mirror=new Map([...this.parameters].map(([name,v])=>[name,{shape:v.shape.slice(),values:Float32Array.from(v.dataSync())}]));}
    async syncWeightsAsync(){const entries=[...this.parameters],values=await Promise.all(entries.map(([,v])=>v.data()));
      this.mirror=new Map(entries.map(([name,v],i)=>[name,{shape:v.shape.slice(),values:Float32Array.from(values[i])}]));}
    connectionWeights(mode='actor'){return [...this.mirror].filter(([name])=>mode==='critic'?(name.startsWith('critic_')||name.startsWith('value/')):(!name.startsWith('critic_')&&!name.startsWith('value/')))
      .map(([name,entry])=>({name,...entry}));}
    export(){return {format:'ice-boat-tfjs-ppo-transformer',version:16,observationSchema:OBSERVATION_SCHEMA,observations:OBSERVATIONS,
      contextTicks:CONTEXT_TICKS,modelWidth:MODEL_WIDTH,heads:HEADS,blocks:BLOCKS,feedForwardWidth:FF_WIDTH,criticHidden:[...CRITIC_HIDDEN],
      actions:ACTIONS.map(a=>a.label),rewardSchema:this.rewardSchema,updates:this.updates,steps:this.steps,weights:[...this.mirror].map(([name,e])=>({name,shape:e.shape.slice(),values:Array.from(e.values)}))};}
    import(data) {
      if(data?.format==='ice-boat-tfjs-ppo')throw Error('这是旧版 MLP 模型；Transformer 需要重新训练，旧文件仍可保留');
      const directionMigrated=data?.version===14&&data?.observationSchema==='causal-100tick-state-controls-v8';
      const actionsMigrated=data?.version===14||data?.version===15;
      const expectedActions=actionsMigrated?['—',...ACTIONS.map(a=>a.label)]:ACTIONS.map(a=>a.label);
      if(!data||data.format!=='ice-boat-tfjs-ppo-transformer'||(!directionMigrated&&(![15,16].includes(data.version)||data.observationSchema!==OBSERVATION_SCHEMA))
        ||data.observations!==OBSERVATIONS||data.contextTicks!==CONTEXT_TICKS||data.modelWidth!==MODEL_WIDTH||data.heads!==HEADS
        ||data.blocks!==BLOCKS||data.feedForwardWidth!==FF_WIDTH||JSON.stringify(data.criticHidden)!==JSON.stringify(CRITIC_HIDDEN)
        ||JSON.stringify(data.actions)!==JSON.stringify(expectedActions)||!Array.isArray(data.weights)||data.weights.length!==this.parameters.size)throw Error('Transformer 格式或结构不匹配');
      const tensors=[];
      try{for(const [i,[name,v]] of [...this.parameters].entries()){const e=data.weights[i];
        const legacyOutput=actionsMigrated&&(name==='actions/kernel'||name==='actions/bias');
        const sourceShape=legacyOutput?[...v.shape.slice(0,-1),ACTIONS.length+1]:v.shape;
        const sourceSize=sourceShape.reduce((a,b)=>a*b,1);
        if(e?.name!==name||JSON.stringify(e.shape)!==JSON.stringify(sourceShape)||!Array.isArray(e.values)||e.values.length!==sourceSize||!e.values.every(Number.isFinite))throw Error('Transformer 权重无效');
        // v14 scanned toward A while its labels said clockwise. Permute only
        // the affected input rows, preserving the imported policy exactly.
        let values=e.values;
        if(directionMigrated&&(name==='embedding/kernel'||name==='critic_1/kernel')) {
          values=new Array(e.values.length);const width=e.shape[1];
          for(let row=0;row<OBSERVATIONS;row++) {
            const oldRow=row<36?(36-row)%36:row>=53&&row<=57?110-row:row;
            for(let col=0;col<width;col++)values[row*width+col]=e.values[oldRow*width+col];
          }
        }
        if(legacyOutput) {
          // Remove only the old no-key output column. All remaining logits
          // retain their action labels; their probability is renormalized.
          const width=ACTIONS.length,oldWidth=width+1,rows=sourceSize/oldWidth;
          values=Array.from({length:rows*width},(_,i)=>e.values[Math.floor(i/width)*oldWidth+i%width+1]);
        }
        tensors.push(tf.tensor(values,v.shape));}[...this.parameters.values()].forEach((v,i)=>v.assign(tensors[i]));}
      finally{tensors.forEach(t=>t.dispose());}
      this.updates=Number.isSafeInteger(data.updates)&&data.updates>=0?data.updates:0;this.steps=Number.isSafeInteger(data.steps)&&data.steps>=0?data.steps:0;
      this.rewardSchema=typeof data.rewardSchema==='string'?data.rewardSchema:'legacy-mixed-reward';
      this.optimizer.dispose();this.optimizer=tf.train.adam(this.learningRate,.9,.999,ADAM_EPSILON);this.diagnostics=null;this.syncWeights();return {migrated:directionMigrated||actionsMigrated,directionMigrated,actionsMigrated};
    }
    dispose(){this.optimizer.dispose();for(const v of this.parameters.values())v.dispose();this.ropeCos.dispose();this.ropeSin.dispose();this.causal.dispose();this.parameters.clear();this.mirror.clear();}
  }
  globalThis.IceBoatDeepLearning=Object.freeze({IceBoatPolicy,ACTIONS,OBSERVATIONS,CONTEXT_TICKS,HISTORY_TICKS:CONTEXT_TICKS,
    MODEL_WIDTH,HEADS,BLOCKS,FF_WIDTH,CRITIC_HIDDEN,REWARD_SCALE,REWARD_SCHEMA,DEFAULT_LEARNING_RATE,DEFAULT_BATCH_SIZE,DEFAULT_UPDATE_BATCH_SIZE});
})();
